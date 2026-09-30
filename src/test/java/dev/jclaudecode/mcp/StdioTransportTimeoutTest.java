package dev.jclaudecode.mcp;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import static org.junit.jupiter.api.Assertions.assertThrows;


/**
 * 审查 §2.9(round 490):MCP stdio 读超时后,通道必须被判定为失效。
 *
 * <p><b>要守的能力</b>:超时只代表"调用方不等了",那个读线程仍阻塞在 {@code readLine()} 上。
 * 若放任不管,下一次 {@code receiveLine} 会再起一个线程读<b>同一个</b> reader ——
 * 两个线程并发读同一非线程安全的 BufferedReader 会交错、丢行,通道<b>永久性错乱</b>。
 */
@ResourceLock(Resources.SYSTEM_PROPERTIES)
class StdioTransportTimeoutTest {

    private String previousTimeout;

    @BeforeEach
    void shortenTimeout() {
        previousTimeout = System.getProperty("jcc.mcp.stdio.timeout.ms");
        System.setProperty("jcc.mcp.stdio.timeout.ms", "500");
    }

    @AfterEach
    void restoreTimeout() {
        if (previousTimeout == null) {
            System.clearProperty("jcc.mcp.stdio.timeout.ms");
        } else {
            System.setProperty("jcc.mcp.stdio.timeout.ms", previousTimeout);
        }
    }

    /** 一个"活着但永远不输出一行"的命令:让读线程卡在 readLine 上。 */
    private static List<String> silentCommand() {
        boolean windows = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win");
        return windows
                // 刻意只比读超时(500ms)活得久一点:够触发超时,又不会让 close() 苦等
                // —— 第一版用 ping -n 30,destroy 杀不掉 Windows 的子进程,单测跑了 59 秒
                ? List.of("cmd", "/c", "ping", "-n", "2", "127.0.0.1", ">nul")
                : List.of("sh", "-c", "sleep 2");
    }

    @Test
    void firstReadTimesOut() {
        StdioTransport transport = null;
        try {
            transport = new StdioTransport(silentCommand(), Map.of("PATH", System.getenv("PATH")), null);
            IOException e = assertThrows(IOException.class, transport::receiveLine);
            assertTrue(e.getMessage().contains("超时"), "第一次应报读超时,实际: " + e.getMessage());
        } catch (IOException e) {
            throw new AssertionError("进程启动失败: " + e.getMessage(), e);
        } finally {
            close(transport);
        }
    }

    @Test
    void subsequentReadsFailFastInsteadOfSpawningSecondReader() {
        StdioTransport transport = null;
        try {
            transport = new StdioTransport(silentCommand(), Map.of("PATH", System.getenv("PATH")), null);
            assertThrows(IOException.class, transport::receiveLine);

            // 关键断言:第二次必须报"传输已失效",而不是再起一个读线程去等超时。
            // 只看"是否抛异常"是恒绿的 —— 缺陷态下第二次也会(在又一次超时后)抛。
            // 只有当消息变成"已失效"时,才说明通道被标记过、没有第二个读者。
            IOException second = assertThrows(IOException.class, transport::receiveLine);
            assertTrue(second.getMessage().contains("已失效"),
                    "第二次必须报通道已失效(否则说明又起了一个读线程): " + second.getMessage());

            // 且必须快速返回:不允许再阻塞一个完整的超时周期。
            // 缺陷态(没置失效位)下这里会再等 500ms 才报错,届时才 500ms > 400ms → 红。
            long started = System.nanoTime();
            IOException third = assertThrows(IOException.class, transport::receiveLine);
            long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
            assertTrue(third.getMessage().contains("已失效"), third.getMessage());
            assertTrue(elapsedMs < 400,
                    "通道已失效后应立即返回,不应再等一个超时周期,实际 " + elapsedMs + "ms");
        } catch (IOException e) {
            throw new AssertionError("进程启动失败: " + e.getMessage(), e);
        } finally {
            close(transport);
        }
    }

    @Test
    void normalTransportIsNotMarkedBroken() throws Exception {
        // 反向断言:正常读到的传输不应被误标失效(防止"为了安全而全禁")
        boolean windows = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win");
        List<String> echo = windows ? List.of("cmd", "/c", "echo", "hi") : List.of("sh", "-c", "echo hi");
        StdioTransport transport = new StdioTransport(echo, Map.of("PATH", System.getenv("PATH")), null);
        try {
            assertEquals("hi", transport.receiveLine().trim());
        } finally {
            close(transport);
        }
    }

    private static void close(StdioTransport transport) {
        if (transport == null) {
            return;
        }
        try {
            transport.close();
        } catch (IOException ignored) {
            // 收尾失败不影响断言
        }
    }
}
