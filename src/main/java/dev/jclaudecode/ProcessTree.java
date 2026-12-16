package dev.jclaudecode;

import java.util.concurrent.TimeUnit;
import java.util.function.LongPredicate;

/**
 * 进程树终止的平台口径(R523,审查挂账 3 / notes/430)。
 *
 * <p><b>为什么要有这个类</b>:"终止整棵树"这件事在三处出现过,而口径不一致 ——
 * {@link dev.jclaudecode.tool.BashTool} R452 的 Windows 路径先走
 * {@code taskkill /PID <pid> /T /F}(内核级树杀,一次到位),而
 * {@link dev.jclaudecode.mcp.StdioTransport} R512 只用 JVM 级
 * {@code descendants().forEach(destroy)}。后者在 Windows 上有个窄但真实的竞态:
 * {@code descendants()} 返回的是<b>快照</b>,快照之后才 spawn 的孙进程不在表里,
 * 会作为孤儿继续占端口/锁/内存 —— 正是 R452 立项要解决的那个形态,只是换了个调用点。
 * taskkill /T 由内核一次性完成,没有这个窗口。
 *
 * <p><b>只收"怎么杀",不收"等多久"</b>:体面退出的宽限期在各调用方是<b>不同的语义</b> ——
 * Bash 超时要它立刻死(2 秒)、{@code /tasks kill} 是用户明令(完全不等)、
 * MCP server 关闭要给它 flush 状态与关连接的时间(3 秒)。把宽限期也统一,
 * 等于把这三件不同的事混成一件事。所以这里只提供杀树的原语,等待与强杀兜底
 * 留给调用方各自决定。
 *
 * <p><b>不抛异常</b>:杀进程失败不是需要向上传播的故障 —— 调用方紧随其后的
 * {@code waitFor} + {@code destroyForcibly} 才是真正的兜底。taskkill 不存在或
 * 执行失败时静默退回 JVM 级路径。
 */
public final class ProcessTree {

    private ProcessTree() {
    }

    /**
     * 终止进程及其全部后代(平台口径),并顺手 {@code destroy} 本进程。
     *
     * <p>POSIX 上尝试自底向上杀:{@code descendants()} 先杀子孙、再 {@code destroy} 本人。
     * 但 <b>{@code ProcessHandle.descendants()} 的 JDK 文档不保证遍历顺序</b>(返回无序
     * {@code Stream}),此前注释把"未保证的行为"当成"已保证自底向上"来论证并不成立。
     * 真正的兜底是调用方紧随其后的 {@code waitFor} + {@code destroyForcibly}
     * (以及 Windows 侧的 {@code taskkill /T /F} 内核级树杀),不依赖这里的顺序;
     * 本轮未实测到孙进程逃逸,故只更正注释,不改实现。
     *
     * @param process 要终止的进程(可以是已退出的进程,{@code destroy} 无害)
     */
    public static void killTree(Process process) {
        killTree(process, isWindows(), ProcessTree::taskkill);
    }

    /**
     * {@link #killTree(Process)} 的包内可注入变体（第 10 批测试接缝）：把「是否 Windows」与
     * 「taskkill 是否成功」两个外部条件外提，使「taskkill 返回 false → JVM 回退清理后代」分支
     * 可以被决定论测试（不改生产语义；生产入口永远传 {@code isWindows()} 与真实
     * {@link #taskkill(long)}）。
     *
     * @param process  要终止的进程
     * @param windows  是否按 Windows 口径处理；{@code false} 直接走 JVM 后代替换
     * @param taskkill 返回 {@code true} 表示内核级树杀成功；{@code false} 时必须回退到
     *                 {@code descendants().forEach(destroy)} + {@code destroy}
     */
    static void killTree(Process process, boolean windows, LongPredicate taskkill) {
        if (!windows || !taskkill.test(process.pid())) {
            process.descendants().forEach(ProcessHandle::destroy);
        }
        process.destroy();
    }

    /**
     * 按 pid 终止进程及其全部后代(平台口径)。当前进程不可用时静默返回。
     *
     * @param pid 目标进程 id(可能已退出,或本 JVM 从未 spawn 过它)
     */
    public static void killTree(long pid) {
        killTree(pid, isWindows(), ProcessTree::taskkill);
    }

    /**
     * {@link #killTree(long)} 的包内可注入变体（第 10 批测试接缝），语义与
     * {@link #killTree(Process, boolean, LongPredicate)} 同款：{@code taskkill} 返回
     * {@code false} 时必须回退到 JVM 句柄清理（后代 + 本人），而不是静默留下半棵树。
     *
     * @param pid      目标进程 id
     * @param windows  是否按 Windows 口径处理
     * @param taskkill 返回 {@code true} 表示内核级树杀成功
     */
    static void killTree(long pid, boolean windows, LongPredicate taskkill) {
        ProcessHandle.of(pid).ifPresent(handle -> {
            if (!windows || !taskkill.test(pid)) {
                handle.descendants().forEach(ProcessHandle::destroy);
                handle.destroy();
            }
        });
    }

    /** Windows 专用:{@code taskkill /PID <pid> /T /F} 内核级树杀,输出丢弃防撑满管道。 */
    private static boolean taskkill(long pid) {
        Process helper = null;
        try {
            helper = new ProcessBuilder("taskkill", "/PID", String.valueOf(pid), "/T", "/F")
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start();
            return helper.waitFor(5, TimeUnit.SECONDS) && helper.exitValue() == 0;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (java.io.IOException | SecurityException e) {
            return false;
        } finally {
            // 超时或中断时回收辅助进程，由调用方走 JVM 回退。
            if (helper != null && helper.isAlive()) {
                helper.destroyForcibly();
            }
        }
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win");
    }
}
