package dev.jclaudecode;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ProcessTree} 的公共入口直测（批次 9 补：此前全仓没有用例直接调这两个重载，
 * 只有 Bash 工具测试间接触及）。
 *
 * <p>覆盖四类场景：{@code killTree(Process)} 与 {@code killTree(long pid)} 能终止真实存活的
 * 子进程；目标已退出时两个入口都安静返回、不抛异常；<b>「taskkill 返回 false → JVM 回退」</b>
 * 分支（第 10 批）：经包内接缝注入「taskkill 失败」，断言回退确实清理了后代进程 —— 旧实现
 * （Windows 上忽略 taskkill 结果、不做 descendants 回退）下该用例会因后代仍存活而变红。
 */
class ProcessTreeTest {

    @Test
    void killTreeProcessTerminatesLiveChild() throws Exception {
        Process child = startSleeper();
        try {
            assertTimeoutPreemptively(Duration.ofSeconds(15), () -> {
                ProcessTree.killTree(child);
                assertTrue(child.waitFor(5, TimeUnit.SECONDS),
                        "killTree(Process) 必须在 5s 内终止存活子进程");
            });
            assertFalse(child.isAlive(), "子进程应已被终止");
        } finally {
            child.destroyForcibly();
        }
    }

    @Test
    void killTreeByPidTerminatesLiveProcess() throws Exception {
        Process child = startSleeper();
        try {
            long pid = child.pid();
            assertTimeoutPreemptively(Duration.ofSeconds(15), () -> {
                ProcessTree.killTree(pid);
                assertTrue(child.waitFor(5, TimeUnit.SECONDS),
                        "killTree(pid) 必须在 5s 内终止存活目标进程");
            });
            assertFalse(child.isAlive(), "目标进程应已被终止");
        } finally {
            child.destroyForcibly();
        }
    }

    @Test
    void killTreeToleratesProcessThatAlreadyExited() throws Exception {
        Process done = shortLived();
        assertTrue(done.waitFor(5, TimeUnit.SECONDS), "前置：短命进程应在 5s 内自行退出");
        assertDoesNotThrow(() -> ProcessTree.killTree(done), "已退出进程不得让 killTree(Process) 抛异常");
        assertDoesNotThrow(() -> ProcessTree.killTree(done.pid()), "已退出 pid 不得让 killTree(long) 抛异常");
    }

    /**
     * OPEN-ITEMS §2.19 决定论回归（第 10 批）：Windows 下 taskkill 返回失败（非 0 / 超时 / 无法启动）时，
     * 必须回退到 JVM 句柄清理并连后代一起结束 —— 旧实现直接忽略失败结果，半棵树留在后台。
     */
    @Test
    void taskkillFailureFallsBackToDestroyingProcessAndDescendants() throws Exception {
        Process parent = startTreeWithChild();
        ProcessHandle descendant = awaitDescendant(parent);
        try {
            assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
                ProcessTree.killTree(parent, true, ignored -> false); // 模拟 taskkill 失败
                assertTrue(parent.waitFor(5, TimeUnit.SECONDS), "回退路径也必须终止父进程");
                awaitExit(descendant, "taskkill 失败时 JVM 回退必须连后代进程一起清理（旧实现会留下孤儿）");
            });
        } finally {
            parent.destroyForcibly();
            descendant.destroyForcibly();
        }
    }

    /** §2.19 的 pid 重载：旧实现在 Windows 上 taskkill 后直接 return，失败即两代全留。 */
    @Test
    void taskkillFailureByPidFallsBackToDestroyingWholeTree() throws Exception {
        Process parent = startTreeWithChild();
        ProcessHandle descendant = awaitDescendant(parent);
        try {
            assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
                ProcessTree.killTree(parent.pid(), true, ignored -> false); // 模拟 taskkill 失败
                assertTrue(parent.waitFor(5, TimeUnit.SECONDS), "回退路径也必须终止目标进程");
                awaitExit(descendant, "killTree(pid) 的 taskkill 失败回退必须清理后代进程");
            });
        } finally {
            parent.destroyForcibly();
            descendant.destroyForcibly();
        }
    }

    /** 起一个存活约 30 秒、不做任何输出的子进程；测试结束由调用方兜底强杀。 */
    private static Process startSleeper() throws IOException {
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        ProcessBuilder pb = windows
                ? new ProcessBuilder("cmd", "/c", "ping", "-n", "30", "127.0.0.1")
                : new ProcessBuilder("sleep", "30");
        pb.redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD);
        return pb.start();
    }

    /** 起一个带子进程的父进程（父进程存活约 30 秒，子进程由父进程拉起）。 */
    private static Process startTreeWithChild() throws IOException {
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        ProcessBuilder pb = windows
                ? new ProcessBuilder("cmd", "/c", "ping", "-n", "30", "127.0.0.1")
                : new ProcessBuilder("sh", "-c", "sleep 30 & wait");
        pb.redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD);
        return pb.start();
    }

    /** 等父进程真正拉起后代（最多 5s）；拉不起来说明前置失败，直接让用例报错。 */
    private static ProcessHandle awaitDescendant(Process parent) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            var it = parent.descendants().iterator();
            if (it.hasNext()) {
                return it.next();
            }
            Thread.sleep(50);
        }
        throw new AssertionError("前置失败：父进程未在 5s 内拉起后代进程");
    }

    private static void awaitExit(ProcessHandle handle, String message) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (handle.isAlive() && System.nanoTime() < deadline) {
            Thread.sleep(50);
        }
        assertFalse(handle.isAlive(), message);
    }

    /** 起一个立即退出的短命进程（用于「目标已退出」场景）。 */
    private static Process shortLived() throws IOException {
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        ProcessBuilder pb = windows
                ? new ProcessBuilder("cmd", "/c", "exit", "0")
                : new ProcessBuilder("true");
        pb.redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD);
        return pb.start();
    }
}