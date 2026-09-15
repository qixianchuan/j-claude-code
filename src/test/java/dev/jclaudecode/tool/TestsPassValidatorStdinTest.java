package dev.jclaudecode.tool;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 审查 §3.6(round 508):验证命令若读 stdin,不得挂死(超时必须可达)。
 *
 * <p>此前 {@code defaultRunner} 先 {@code readAllBytes} 再 {@code waitFor},且<b>从不关闭</b>
 * 子进程 stdin —— 读 stdin 的命令会一直等,读取与 waitFor 双双挂死,300s 超时永远不触发。
 * 修法:关 stdin + 独立线程抽干输出。
 *
 * <p>断言方式:跑一条"读 stdin、遇 EOF 即退出"的命令 —— stdin 被正确关闭时应立即结束。
 */
class TestsPassValidatorStdinTest {

    @TempDir
    Path dir;

    @Test
    void commandReadingStdinDoesNotHang() {
        // Windows: findstr 读 stdin,遇 EOF 退出;非 Windows: cat 同理
        String cmd = System.getProperty("os.name", "").toLowerCase().contains("win")
                ? "findstr /v zzzz-no-such-line"
                : "cat";

        TestsPassValidator.Runner.Result result = assertTimeoutPreemptively(Duration.ofSeconds(20),
                () -> TestsPassValidator.defaultRunner().run(cmd, dir),
                "读 stdin 的验证命令不应挂死(stdin 应被关闭)");

        // 断言"正常结束"而非"超时兜底":超时路径返回哨兵 -1。命令本身的退出码不重要
        // (findstr 无匹配行会返回 1),关键是它读到了 EOF 并退出,而不是一直等 stdin。
        assertTrue(result.exitCode() != -1,
                "命令应正常结束(而不是走 300s 超时兜底),实际输出: " + result.outputTail());
    }
}
