package dev.jclaudecode.tool;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 审查第 2 批 C 路：{@code Hooks.runShell} 的<b>取消路径</b>（原 {@code :411-413}
 * 的 {@code catch (InterruptedException)}）必须与超时路径共用同一条清理路径。
 *
 * <p><b>为什么这样观测</b>：泄漏形态是"取消返回后子进程还活着、三条虚拟线程还卡在
 * 管道 I/O 上"。{@link Thread#getAllStackTraces()} 在 Java 21 明确不返回虚拟线程，
 * {@code jcmd} 又不适合塞进单测；而"JVM 是否还有本次 hook 派生的存活后代进程"是
 * {@link ProcessHandle} 能逐帧精确判定的事实——杀干净就没有，没杀就一直是 alive。
 * 故以进程树收口为确定性主信号，另配一条源码纪律用例钉住"两条出口共用同一方法"，
 * 让"同一事实两张表、只改一张"这类回归无法再悄悄发生。
 *
 * <p><b>为什么不用 sleep 赌时序</b>：取消时机由 {@link CountDownLatch} +
 * {@code ProcessHandle} 有界轮询卡到"子进程确实已启动（{@code waitFor} 正在阻塞）"，
 * 收口断言也是"N 毫秒内条件成立"的有界轮询，两处都是可判定条件而非固定等待。
 * 命令特意睡眠 20s、超时传 60s，保证 interrupt 命中的一定是取消路径而非超时/正常路径。
 */
class HooksCancelCleanupTest {

    /** 反射取 private static runShell：测试接缝不侵入生产代码，先红阶段也能编译。 */
    private static final Method RUN_SHELL = findRunShell();

    private static Method findRunShell() {
        try {
            Method m = Hooks.class.getDeclaredMethod("runShell",
                    String.class, String.class, Path.class, long.class);
            m.setAccessible(true);
            return m;
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("Hooks.runShell 签名应为 (String,String,Path,long)", e);
        }
    }

    /** 当前 JVM 的全部存活后代进程（含孙进程），用于判定进程树是否真的收口。 */
    private static Set<Long> descendantPids() {
        return ProcessHandle.current().descendants()
                .map(ProcessHandle::pid)
                .collect(Collectors.toSet());
    }

    /** 相对基线新增的后代进程 pid；空集 = 本次 hook 的进程树已全部退出。 */
    private static Set<Long> newDescendants(Set<Long> baseline) {
        return ProcessHandle.current().descendants()
                .map(ProcessHandle::pid)
                .filter(pid -> !baseline.contains(pid))
                .collect(Collectors.toSet());
    }

    /** 有界轮询直到出现新增后代进程，返回其 pid 集合（超时返回当时的集合）。 */
    private static Set<Long> awaitNewDescendants(Set<Long> baseline, long seconds)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        Set<Long> found = Set.of();
        while (System.nanoTime() < deadline) {
            found = newDescendants(baseline);
            if (!found.isEmpty()) {
                return found;
            }
            Thread.sleep(10);
        }
        return found;
    }

    /**
     * 行为用例：取消触发后，进程树（含孙进程）必须在有界时间内收口。
     *
     * <p>先红时应观测到"取消返回后仍残留 N 个后代进程"——这正是只读审查实测到的
     * 残留子进程；后绿时清理方法会杀树 + 断写端，后代集合应收敛为空。
     */
    @Test
    void cancelPathKillsProcessTreeWithinDeadline(@TempDir Path dir) throws Exception {
        Set<Long> baseline = descendantPids();
        // 20s 长睡眠：取消之前 waitFor 绝不返回、也远未触及 60s 超时。
        // Windows 走 Start-Sleep（powershell 自身睡眠，不派生孙进程）；POSIX 用 exec
        // 让 sh 被 sleep 替换，同样是单进程 —— 是否收口完全由生产清理决定，不由命令决定。
        String command = ShellRunner.isWindows()
                ? "Start-Sleep -Seconds 20"
                : "exec sleep 20";
        // 大于管道缓冲的 stdin + 钩子不读 stdin：stdinWriter 卡在 write 上，
        // outDrain/errDrain 卡在 read 上。这正是批次 1 挂账 6.5 与本次实测的
        // "3 条虚拟线程仍存活"泄漏形态，也逼着清理必须显式 close 写端才能收口。
        String stdin = "x".repeat(200_000);

        CountDownLatch started = new CountDownLatch(1);
        AtomicReference<Hooks.Result> result = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread runner = new Thread(() -> {
            started.countDown();
            try {
                result.set((Hooks.Result) RUN_SHELL.invoke(null, command, stdin, dir, 60_000L));
            } catch (Throwable t) {
                failure.set(t);
            }
        }, "jcc-hooks-cancel-runner");
        runner.setDaemon(true);
        try {
            runner.start();
            assertTrue(started.await(5, TimeUnit.SECONDS), "runner 应已启动");

            // 卡取消时机：等到 JVM 出现本次新增的后代进程 —— 说明 shell 已 start()、
            // waitFor(60s) 正在阻塞，此刻 interrupt() 必然命中取消路径。
            Set<Long> spawned = awaitNewDescendants(baseline, 10);
            assertFalse(spawned.isEmpty(),
                    "hook 子进程必须已启动，否则取消时机不成立（不能靠 sleep 猜）");

            runner.interrupt();                       // waitFor 抛 InterruptedException → 取消路径
            runner.join(TimeUnit.SECONDS.toMillis(15));
            assertFalse(runner.isAlive(), "取消后 runShell 必须在有界时间内返回");
            assertNull(failure.get(), "runShell 不应抛出未捕获异常: " + failure.get());
            Hooks.Result r = result.get();
            assertNotNull(r, "runShell 必须返回 Result");
            assertEquals(-1, r.exitCode(), "取消应返回 -1（未执行）");
            assertTrue(r.stderr().contains("中断"),
                    "必须走取消（中断）路径，而非超时/正常路径: " + r.stderr());

            // 主断言：取消返回后，进程树（含孙进程）必须在 3s 内全部收口。
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            Set<Long> alive = spawned;
            while (System.nanoTime() < deadline) {
                alive = newDescendants(baseline);
                if (alive.isEmpty()) {
                    break;
                }
                Thread.sleep(10);
            }
            assertTrue(alive.isEmpty(),
                    "取消路径必须杀掉进程树并断开 stdin 写端；取消返回后仍残留 "
                            + alive.size() + " 个后代进程 pid=" + alive
                            + "（先红时此数非零，正是被审查实测到的残留）");
        } finally {
            // 兜底清场：先红时生产代码不清理，20s 的 shell 会泄漏到本用例之外并污染
            // 后续测试；无论断言成败都强制收掉，且不让 daemon runner 继续持有已死进程。
            for (long pid : newDescendants(baseline)) {
                ProcessHandle.of(pid).ifPresent(ProcessHandle::destroyForcibly);
            }
            runner.interrupt();
        }
    }

    /**
     * 源码纪律用例：取消与超时两条失败出口必须调用<b>同一个</b>清理方法，且该方法
     * 复用批次 1 已落地的三件手法（杀进程树 / 断 stdin 写端 / 有界 join）。
     *
     * <p><b>为什么除行为用例外还要这一条</b>：行为用例证明"这次取消没收干净"，但挡不住
     * 将来有人只给取消分支补一份平行实现、超时分支另写一份——那正是 §8.2 漏修的形态。
     * 本仓 {@code HooksStdinWriterAuditTest} / {@code SingleExitDisciplineTest} 同款手法，
     * 把"注释里的规矩"钉成可执行断言。
     */
    @Test
    void cancelAndTimeoutShareOneCleanupMethod() throws Exception {
        Path src = Path.of("src", "main", "java", "dev", "jclaudecode", "tool", "Hooks.java");
        assertTrue(Files.isRegularFile(src),
                "必须能读到 Hooks.java（Maven 工作目录应为项目根），否则会零命中式假绿");
        String code = Files.readString(src, StandardCharsets.UTF_8);

        // 1) 统一清理方法存在，且复用批次 1 的三件手法。
        int method = code.indexOf("private static Result abortAndCleanup(");
        assertTrue(method >= 0,
                "取消与超时必须共用同一个 abortAndCleanup(...) 清理方法，不能各写一份"
                        + "（§8.2 的教训：同一个事实两张表，只改了一张）");
        int next = code.indexOf("\n    private static", method + 1);
        String body = code.substring(method, next < 0 ? code.length() : next);
        assertTrue(body.contains("destroyForcibly()"), "统一清理必须杀进程树");
        assertTrue(body.contains("getOutputStream().close()"),
                "统一清理必须复用批次 1 的 p.getOutputStream().close() 手法（唤醒卡在 write 的 stdinWriter）");
        assertTrue(body.contains("stdinWriter.join"), "统一清理必须有界 join 收口虚拟线程");
        assertTrue(body.contains("Thread.interrupted()") || body.contains("interrupt()"),
                "统一清理必须处理中断标记，避免 join 在置位时立即抛出、树杀不完整");

        // 2) 取消路径（原 Hooks.runShell:411-413 零清理处）必须调用它。
        // 锚点带 "} ... e) {" 而非裸 "catch (":类注释里有
        // {@code catch (InterruptedException)}、stdinWriter lambda 里有
        // "catch (IOException ignored)"，裸串会把截取范围串到别处，造成假红/假绿。
        int cancel = code.indexOf("} catch (InterruptedException e) {");
        assertTrue(cancel >= 0, "runShell 必须存在取消分支");
        int cancelEnd = code.indexOf("} catch (IOException e) {", cancel);
        assertTrue(cancelEnd > cancel, "自检：截取到的应是取消分支");
        assertTrue(code.substring(cancel, cancelEnd).contains("abortAndCleanup("),
                "取消路径不能只 interrupt()+return：这正是本轮审查实测到的零清理缺陷");

        // 3) 超时路径也必须调用同一个方法（防止只给取消另起一份平行实现）。
        int timeout = code.indexOf("if (!finished)");
        assertTrue(timeout >= 0, "runShell 必须存在超时分支");
        assertTrue(code.substring(timeout, code.indexOf("}", timeout)).contains("abortAndCleanup("),
                "超时路径必须与取消路径调用同一 abortAndCleanup(...)，不得另起平行实现");
    }
}
