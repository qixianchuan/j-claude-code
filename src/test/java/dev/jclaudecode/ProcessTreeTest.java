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
 * <p>覆盖三个场景：{@code killTree(Process)} 与 {@code killTree(long pid)} 能终止真实存活
 * 的子进程；目标已退出时两个入口都安静返回、不抛异常。
 *
 * <p><b>做不到的事（如实记录）</b>：「Windows 上 taskkill 失败 → JVM 句柄回退」这条分支
 * 无法在不引入注入接缝的前提下构造确定性的活进程失败条件（同用户子进程的 taskkill 总是成功），
 * 所以本类只直测成功路径与已退出容忍，回退分支靠代码审查 + {@code BashProcessTreeTest}
 * 的进程树级用例兜底，不冒充回归锚点。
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

    /** 起一个存活约 30 秒、不做任何输出的子进程；测试结束由调用方兜底强杀。 */
    private static Process startSleeper() throws IOException {
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        ProcessBuilder pb = windows
                ? new ProcessBuilder("cmd", "/c", "ping", "-n", "30", "127.0.0.1")
                : new ProcessBuilder("sleep", "30");
        pb.redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD);
        return pb.start();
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