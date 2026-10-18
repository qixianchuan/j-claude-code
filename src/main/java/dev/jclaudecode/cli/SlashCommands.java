package dev.jclaudecode.cli;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 斜杠命令清单:REPL({@code Cli})与全屏 TUI({@code Fullscreen})的<b>单一来源</b>。
 *
 * <p><b>要解决什么</b>:两套命令面各自实现(REPL 在 {@code Cli.run()} 的 if 链,TUI 在
 * {@code Fullscreen.slashCommands()} 的表),历史上出现过漂移。此前的守护手段是
 * {@code SlashCommandParityTest} 用正则从两侧源码里抽 {@code equals("/xxx")} 字面量再比对 ——
 * 能挡住"漏实现",但有两个问题:
 * <ul>
 *   <li>它守的是<b>字面量形态</b>:任一侧改用常量或表驱动(如 R527 把 TUI 改成命令表)就会误报;</li>
 *   <li>它是<b>事后检测</b>:新增命令仍然要人记住"两处都要写",漏了才发现。</li>
 * </ul>
 *
 * <p><b>现在的分工</b>:
 * <ul>
 *   <li>本类 = <b>规格</b>(有哪些命令、各自有哪些别名);</li>
 *   <li>两侧源码 = <b>实现</b>(各自怎么执行、输出到哪里);</li>
 *   <li>{@code SlashCommandParityTest} 做双向校验:源码里出现的命令名必须都在本表,
 *       本表里的也必须都在两侧出现 —— 新增命令若忘了加表,或加了表却没实现,都会红。</li>
 * </ul>
 *
 * <p><b>刻意不包含什么</b>:不含 {@code summary} / {@code mutating}(副作用等级)等字段。
 * 当前没有生产代码消费它们,加上就是死字段;真正需要时(例如把 {@code /help} 文案和
 * 权限提示改成由表生成)再连同消费者一起加,而不是先建一个"将来可能有用"的壳。
 *
 * <p><b>为什么不含执行逻辑</b>:REPL 把结果写到 {@code PrintStream},TUI 写到
 * {@code state.notice} —— 这个差异需要"输出槽抽象"才能收敛,属独立的结构性重构
 * (见 {@code docs/code-review-2026-10-18-变更集复审.md} §5.3 第 3 步)。
 * 本类只收敛"有哪些命令"这一层。
 */
public final class SlashCommands {

    private SlashCommands() {
    }

    /**
     * 一条命令的规格。
     *
     * @param name    主名(带斜杠)
     * @param aliases 别名(可空列表);别名与主名一样会被计入手头命令集合
     */
    public record Entry(String name, List<String> aliases) {

        /** 主名 + 别名的扁平集合。 */
        public Set<String> allNames() {
            Set<String> out = new LinkedHashSet<>();
            out.add(name);
            out.addAll(aliases);
            return out;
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
        return out;
    }

    /**
     * 判断一个名称是否是已知命令(含别名)。
     *
     * <p>注意:它只回答"这个名字存不存在",不代表当前侧已实现 —— 是否实现由
     * {@code SlashCommandParityTest} 双向校验。
     *
     * @param name 带斜杠的命令名
     * @return true 表示在规格内
     */
    public static boolean isKnown(String name) {
        return name != null && names().contains(name);
    }
}
