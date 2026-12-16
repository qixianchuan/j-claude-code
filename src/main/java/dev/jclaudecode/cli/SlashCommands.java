package dev.jclaudecode.cli;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 斜杠命令清单:REPL({@code Cli})与全屏 TUI({@code Fullscreen})的<b>测试期规格</b>。
 *
 * <p><b>它不是什么</b>:不是命令分派的运行时单一来源。两侧仍各自硬编码分派
 * (REPL 在 {@code Cli.run()} 的 if 链,TUI 在 {@code Fullscreen.slashCommands()} 的表)。
 * 生产代码只有 TUI 的 {@code /help}({@code Fullscreen.helpText()})消费 {@link #ALL}
 * 生成帮助文本,分派逻辑本身不引用本表。它的主要价值是把"应该有哪些命令"变成可执行断言。
 *
 * <p><b>要解决什么</b>:两套命令面历史上出现过漂移。此前 {@code SlashCommandParityTest}
 * 用正则从两侧源码抽 {@code equals("/xxx")} 字面量再互相比对 —— 能挡住"漏实现",
 * 但守的是字面量形态,且没有独立规格:两侧同时漏掉同一个命令时测试仍绿。
 * 现在测试改为"实现 vs 本表",漏加规格或加了规格漏实现都会红。
 *
 * <p><b>校验边界</b>:
 * <ul>
 *   <li>REPL 与 TUI 都校验<b>主名 + 别名</b>;{@code /quit} 是 {@code /exit} 的别名,
 *       两端都接受(REPL 另支持不带斜杠的 {@code exit}/{@code quit} 便捷退出);</li>
 *   <li>{@code /quit} 与 {@code /exit} 的行为等价性由 {@code BranchNoticeIntegrationTest}
 *       直驱验证;</li>
 *   <li>只守命令名集合。参数解析、副作用与输出文案仍由各自用例守。</li>
 * </ul>
 *
 * <p><b>刻意不包含什么</b>:不含 {@code summary} / {@code mutating}(副作用等级)等字段。
 * 当前没有生产代码消费它们,加上就是死字段;真正需要时(例如把 {@code /help} 文案和
 * 权限提示改成由表生成)再连同消费者一起加,而不是先建一个"将来可能有用"的壳。
 *
 * <p><b>为什么不含执行逻辑</b>:REPL 把结果写到 {@code PrintStream},TUI 写到
 * {@code state.notice} —— 这个差异需要"输出槽抽象"才能收敛,属独立的结构性重构
 * (见 {@code docs/code-review-2026-10-18-变更集复审.md} §5.3 第 3 步)。
 * 第 23 批审查决策:保留当前分层(REPL 与 TUI 各自承担并发/输出/副作用语义),
 * 该结构性重构作为 v0.8 专项另行立项,不在 review 批次内机械合并。
 * 本类只收敛"有哪些命令"这一层。
 */
public final class SlashCommands {

    private SlashCommands() {
    }

    /**
     * 一条命令的规格。
     *
     * @param name    主名(带斜杠)
     * @param aliases 别名;null 视为空列表,构造时防御性复制
     */
    public record Entry(String name, List<String> aliases) {

        public Entry {
            aliases = aliases == null ? List.of() : List.copyOf(aliases);
        }

        /** 主名 + 别名的扁平集合(不可变)。 */
        public Set<String> allNames() {
            Set<String> out = new LinkedHashSet<>();
            out.add(name);
            out.addAll(aliases);
            return Set.copyOf(out);
        }
    }

    /**
     * 全部命令。顺序按"会话生命周期"大致排列,仅便于阅读,<b>不构成匹配优先级契约</b> ——
     * 真正的匹配顺序由各侧实现决定(两侧都必须先匹配具体命令、再落到未知命令兜底)。
     */
    public static final List<Entry> ALL = List.of(
            new Entry("/exit", List.of("/quit")),
            new Entry("/help", List.of()),
            new Entry("/clear", List.of()),
            new Entry("/compact", List.of()),
            new Entry("/rewind", List.of()),
            new Entry("/restore", List.of()),
            new Entry("/export", List.of()),
            new Entry("/history", List.of()),
            new Entry("/usage", List.of()),
            new Entry("/status", List.of()),
            new Entry("/mode", List.of()),
            new Entry("/plan", List.of()),
            new Entry("/effort", List.of()),
            new Entry("/model", List.of()),
            new Entry("/models", List.of()),
            new Entry("/theme", List.of()),
            new Entry("/init", List.of()),
            new Entry("/doctor", List.of()),
            new Entry("/diff", List.of()),
            new Entry("/todo", List.of()),
            new Entry("/tasks", List.of()),
            new Entry("/goal", List.of()),
            new Entry("/sessions", List.of()),
            new Entry("/cleanup", List.of()),
            new Entry("/audit", List.of()),
            new Entry("/mcp", List.of()),
            new Entry("/trust-hooks", List.of()),
            new Entry("/trust-mcp", List.of())
    );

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
