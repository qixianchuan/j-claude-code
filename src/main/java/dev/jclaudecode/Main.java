package dev.jclaudecode;

import dev.jclaudecode.cli.Cli;

/**
 * jClaudeCode 进程入口:只负责把命令行参数原样交给 {@link Cli},并把 {@link Cli#run(String[])}
 * 返回的退出码通过 {@link System#exit(int)} 反馈给操作系统。
 *
 * <p><b>职责边界</b>:本类刻意保持"零业务逻辑"。参数解析、会话创建、TUI/headless 分支、
 * MCP 连接等全部下沉到 {@link Cli}。这样设计有两个目的:
 * <ul>
 *   <li>让 {@link Cli#run(String[])} 可以在测试中直接调用(它返回 int 而不调用
 *       {@code System.exit},不会杀掉测试 JVM);</li>
 *   <li>让"退出码"这一唯一副作用集中在本类,便于在无 tty 的环境(如 IDE 里)替换入口。</li>
 * </ul>
 *
 * <p><b>设计取舍</b>:本类不做顶层异常兜底(不写 {@code try/catch (Throwable)})。
 * 若 {@link Cli#run(String[])} 抛出未检查异常,栈追踪会直接打到 stderr 并由 JVM 以
 * 退出码 1 结束——保留原始栈信息比"打印一行友好提示"更有利于定位问题;
 * 而"预期内"的失败(密钥缺失、会话创建失败等)统一由 {@link Cli#run(String[])} 内部
 * 捕获并返回约定退出码,不冒泡到这里。
 *
 * <p><b>协作方</b>:{@link Cli}(唯一下游)。
 */
public final class Main {

    /**
     * 进程入口:透传 {@code args} 给 {@link Cli#run(String[])},并以返回值作为进程退出码。
     *
     * <p><b>{@code args} 为 null 的行为</b>:本方法不做判空,而是直接把 {@code null}
     * 传给 {@link Cli#run(String[])}。而 {@link Cli#run(String[])} 内部用
     * {@code args.length} 做循环上界,因此传 {@code null} 会立即抛
     * {@link NullPointerException} 并以退出码 1 结束。这是有意的失败快速(fail-fast):
     * JVM 规范保证 {@code main} 的 {@code args} 永不为 {@code null},
     * 附加判空只会掩盖调用方的契约破坏。
     *
     * <p><b>退出码约定</b>(由 {@link Cli#run(String[])} 定义,此处仅传递):
     * <ul>
     *   <li>{@code 0} —— 正常结束,或 {@code -h/--help} 打印完帮助;</li>
     *   <li>{@code 1} —— 运行期错误(会话创建/落盘失败、provider 初始化之外的异常、恢复会话失败等);</li>
     *   <li>{@code 2} —— 命令行参数错误(未知参数、缺少选项值、模型/密钥缺失),
     *       以及 headless 模式命中 {@code max_turns} 上限;</li>
     *   <li>{@code 4} —— headless 模式命中成本预算上限({@code budget_exceeded},
     *       由 {@code Cli.headless} 按 {@code stopReason} 映射);</li>
     *   <li>{@code 5} —— 结构化输出不符合 {@code --json-schema} 校验(由 {@code Cli.headless} 返回);</li>
     *   <li>{@code 130} —— 被 {@link InterruptedException} 中断(惯例的 128+SIGINT)。</li>
     * </ul>
     *
     * @param args 原始命令行参数(可为 {@code null},见上文 fail-fast 说明)
     */
    public static void main(String[] args) {
        System.exit(Cli.run(args));
    }
}
