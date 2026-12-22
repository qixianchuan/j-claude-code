package dev.jclaudecode.cli;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 斜杠命令单一来源：命令清单 + 参数/别名匹配规则（{@link #ALL}、{@link #parse(String)}）。
 *
 * <p><b>运行时职责</b>：REPL（{@code Cli}）与全屏 TUI（{@code Fullscreen}）都先调用
 * {@link #parse(String)} 得到规范化命令名与参数，再按主名分派；命令名集合、别名归属、
 * 参数形态（仅确认参数 / 接受任意参数 / 仅无参）只在本类维护，两侧不再各写一套匹配条件。
 *
 * <p><b>输出与 handler</b>：多数无异步副作用的命令已收口到 {@link SlashHandlers} 的
 * {@link SlashOutput} 双槽实现（第 43~53 批覆盖 26 条命令，含 TUI `/help` 索引生成）；仅剩
 * 状态/异步语义命令的副作用编排（如 {@code /model} 的会话重建、{@code /goal} 的后台线程执行）
 * 仍留在两端。
 *
 * <p><b>校验边界</b>：
 * <ul>
 *   <li>REPL 与 TUI 都校验<b>主名</b>；别名（如 {@code /quit} → {@code /exit}）由本类
 *       {@link #parse(String)} 统一归一化；</li>
 *   <li>REPL 另支持不带斜杠的 {@code exit}/{@code quit} 便捷退出（不走本类，属 REPL 循环
 *       输入语法，不是斜杠命令）；</li>
 *   <li>命令 handler 的参数解析、副作用与输出文案仍由各自用例守。</li>
 * </ul>
 */
public final class SlashCommands {

    private SlashCommands() {
    }

    /** 命令参数形态（决定 {@link #parse(String)} 的匹配边界）。 */
    public enum Args {
        /** 仅接受无参精确匹配（如 {@code /help}、{@code /status}）。 */
        NONE,
        /** 无参或 {@code <name> <任意参数>}（如 {@code /goal status}、{@code /model foo}）。 */
        ANY,
        /** 仅接受无参或严格的 {@code <name> confirm}（{@code /trust-hooks}、{@code /trust-mcp}）。 */
        CONFIRM_ONLY
    }

    /**
     * 一条命令的规格。
     *
     * @param name    主名(带斜杠)
     * @param aliases 别名;null 视为空列表,构造时防御性复制
     * @param args    参数形态
     */
    public record Entry(String name, List<String> aliases, Args args) {

        public Entry {
            aliases = aliases == null ? List.of() : List.copyOf(aliases);
            if (args == null) {
                args = Args.NONE;
            }
        }

        /** 主名 + 别名的扁平集合(不可变)。 */
        public Set<String> allNames() {
            Set<String> out = new LinkedHashSet<>();
            out.add(name);
            out.addAll(aliases);
            return Set.copyOf(out);
        }
    }

    /** 规范化后的命令调用：{@code name} 总是主名，{@code arg} 是去空白后的参数（无参为空串）。 */
    public record Invocation(String name, String arg) {
    }

    /**
     * 全部命令主名与匹配规则。列表顺序不构成冲突优先级（当前命令名之间不存在"一个名字是另一个
     * 名字 + 空格前缀"的冲突）；匹配时仍按主名 + 别名完整比对。
     */
    public static final List<Entry> ALL = List.of(
            new Entry("/exit", List.of("/quit"), Args.NONE),
            new Entry("/help", List.of(), Args.NONE),
            new Entry("/clear", List.of(), Args.NONE),
            new Entry("/compact", List.of(), Args.ANY),
            new Entry("/rewind", List.of(), Args.ANY),
            new Entry("/restore", List.of(), Args.ANY),
            new Entry("/export", List.of(), Args.ANY),
            new Entry("/history", List.of(), Args.NONE),
            new Entry("/usage", List.of(), Args.ANY),
            new Entry("/status", List.of(), Args.NONE),
            new Entry("/mode", List.of(), Args.ANY),
            new Entry("/plan", List.of(), Args.NONE),
            new Entry("/effort", List.of(), Args.ANY),
            new Entry("/model", List.of(), Args.ANY),
            new Entry("/models", List.of(), Args.ANY),
            new Entry("/theme", List.of(), Args.ANY),
            new Entry("/init", List.of(), Args.NONE),
            new Entry("/doctor", List.of(), Args.ANY),
            new Entry("/diff", List.of(), Args.ANY),
            new Entry("/todo", List.of(), Args.NONE),
            new Entry("/tasks", List.of(), Args.ANY),
            new Entry("/goal", List.of(), Args.ANY),
            new Entry("/sessions", List.of(), Args.ANY),
            new Entry("/cleanup", List.of(), Args.ANY),
            new Entry("/audit", List.of(), Args.ANY),
            new Entry("/mcp", List.of(), Args.NONE),
            new Entry("/trust-hooks", List.of(), Args.CONFIRM_ONLY),
            new Entry("/trust-mcp", List.of(), Args.CONFIRM_ONLY),
            new Entry("/trust-prompts", List.of(), Args.CONFIRM_ONLY)
    );

    /**
     * 解析一行输入是否为已登记斜杠命令，并归一化主名/别名与参数。
     *
     * <p>匹配规则与历史实现逐字等价：
     * <ul>
     *   <li>{@link Args#NONE}：只接受主名或别名精确相等（带任何参数都返回 {@code null}）；</li>
     *   <li>{@link Args#ANY}：接受无参，或 {@code <name> + 空格 + 任意非空参数}；参数统一 strip；</li>
     *   <li>{@link Args#CONFIRM_ONLY}：只接受无参，或与 {@code <name> confirm} 逐字相等
     *       （多空格/多余参数不算，保持两步确认的严格性）。</li>
     * </ul>
     *
     * @param input 原始输入行（可带前后空白）
     * @return 规范化调用；不是已登记斜杠命令时返回 {@code null}
     */
    public static Invocation parse(String input) {
        if (input == null) {
            return null;
        }
        String text = input.strip();
        if (text.isEmpty() || text.charAt(0) != '/') {
            return null;
        }
        for (Entry e : ALL) {
            String matched = exactName(e, text);
            if (matched != null) {
                return new Invocation(e.name(), "");
            }
            if (e.args() == Args.NONE) {
                continue;
            }
            matched = null;
            String rawArg = null;
            if (text.startsWith(e.name() + " ")) {
                matched = e.name();
                rawArg = text.substring(e.name().length() + 1);
            } else {
                for (String alias : e.aliases()) {
                    if (text.startsWith(alias + " ")) {
                        matched = alias;
                        rawArg = text.substring(alias.length() + 1);
                        break;
                    }
                }
            }
            if (matched == null) {
                continue;
            }
            if (e.args() == Args.CONFIRM_ONLY) {
                if (text.equals(matched + " confirm")) {
                    return new Invocation(e.name(), "confirm");
                }
                continue;
            }
            String arg = rawArg == null ? "" : rawArg.strip();
            if (!arg.isEmpty()) {
                return new Invocation(e.name(), arg);
            }
        }
        return null;
    }

    private static String exactName(Entry e, String text) {
        if (text.equals(e.name())) {
            return e.name();
        }
        for (String alias : e.aliases()) {
            if (text.equals(alias)) {
                return alias;
            }
        }
        return null;
    }

    /**
     * 全部命令名(含别名)的扁平集合。
     *
     * @return 不可变集合;每次调用新建(调用方极少,不做缓存以免掩盖"表被改"的事实)
     */
    public static Set<String> names() {
        Set<String> out = new LinkedHashSet<>();
        for (Entry e : ALL) {
            out.addAll(e.allNames());
        }
        return Set.copyOf(out);
    }
}
