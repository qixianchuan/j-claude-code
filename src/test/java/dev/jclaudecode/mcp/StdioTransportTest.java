package dev.jclaudecode.mcp;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** StdioTransport 单元测试(notes/15 §3):启动失败/重复关闭/子进程退出后读取。 */
class StdioTransportTest {

    /** 当前 JVM 的 java 可执行文件(Windows 为 java.exe)。 */
    private static String javaBin() {
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        return Path.of(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java").toString();
    }

    @Test
    void spawnFailureThrowsIOException() {
        // 不存在的二进制:ProcessBuilder#start 抛 IOException,上层据此"警告跳过"而不是崩溃
        assertThrows(IOException.class,
                () -> new StdioTransport(List.of("jcc-no-such-binary-xyz-12345")));
    }

    @Test
    void doubleCloseIsIdempotent() throws Exception {
        // java -version:秒退的短命进程,不留悬挂子进程
        StdioTransport transport = new StdioTransport(List.of(javaBin(), "-version"));
        try {
            transport.close();
            // 二次关闭必须幂等:writer 已关、process 已销毁都不能再抛
            assertDoesNotThrow(transport::close);
        } finally {
            transport.close(); // 兜底回收
        }
    }

    @Test
    void receiveLineAfterProcessExitIsReported() throws Exception {
        StdioTransport transport = new StdioTransport(List.of(javaBin(), "-version"));
        try {
            assertTimeoutPreemptively(Duration.ofSeconds(15), () -> {
                // 当前实现:stdout 关闭(readLine 返回 null)→ 抛 IOException(消息含"已退出")。
                // 关键是不能挂住、也不能抛未检查异常;若将来改为返回 null 表示 EOF,
                // 断言可放宽为 "IOException 或 null",此处按当前实现严格断言。
                IOException ex = assertThrows(IOException.class, transport::receiveLine);
                assertTrue(ex.getMessage().contains("已退出"));
            });
        } finally {
            transport.close();
        }
    }
}
