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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 批次 1 A 路:审查报告 §8.2 的核实与回归测试。
 *
 * <p>{@code receiveLine} 的 InterruptedException 分支此前只 interrupt()+抛 IOException,
 * 不置失效位也不关流 → 下一次调用会起第二个读者,通道永久错乱。修复后两条读失败出口
 * (超时 / 中断)共用 {@code markBrokenAndClose()}。
 *
 * <p>另附一条回归保护:读线程阻塞期间 {@code close()} 必须及时返回 —— 8.2 修复会在
 * 中断/超时路径同步调用 close(),若它挂死就等于把取消路径一起拖死。
 */
@ResourceLock(Resources.SYSTEM_PROPERTIES)
class StdioTransportInterruptAuditTest {

    private static final String PROP = "jcc.mcp.stdio.timeout.ms";
    private static final long TIMEOUT_MS = 2500;

    private String previous;

    @BeforeEach
    void shortenTimeout() {
        previous = System.getProperty(PROP);
        System.setProperty(PROP, String.valueOf(TIMEOUT_MS));
    }

    @AfterEach
    void restoreTimeout() {
        if (previous == null) {
            System.clearProperty(PROP);
        } else {
            System.setProperty(PROP, previous);
        }
    }

    /** 活着但永远不输出一行的命令:让读线程卡在 readLine 上。 */
    private static List<String> silentCommand() {
        boolean windows = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win");
        return windows
                ? List.of("cmd", "/c", "ping", "-n", "20", "127.0.0.1", ">nul")
                : List.of("sh", "-c", "sleep 20");
    }

    private static Map<String, String> env() {
        String path = System.getenv("PATH");
        return path == null ? Map.of() : Map.of("PATH", path);
    }

    private static void closeQuietly(StdioTransport t) {
        if (t == null) {
            return;
        }
        try {
            t.close();
        } catch (IOException ignored) {
            // 收尾失败不影响断言
        }
    }

    /**
     * 8.2:中断分支必须与超时分支同纪律(broken.set(true) + close())。
     *
     * <p>缺陷态:第一次中断只 interrupt()+抛 IOException,旧虚拟线程仍持 BufferedReader 锁,
     * 第二次 receiveLine 会起第二个读者并再等一个完整超时周期 → 既不报"已失效"也不会快速返回。
     */
    @Test
    void interruptDuringReadMarksTransportBrokenAndClosesStream() throws Exception {
        StdioTransport t = null;
        try {
            final StdioTransport transport = new StdioTransport(silentCommand(), env(), null);
            t = transport;
            AtomicReference<IOException> first = new AtomicReference<>();
            Thread caller = new Thread(() -> {
                try {
                    transport.receiveLine();
                } catch (IOException e) {
                    first.set(e);
                }
            }, "audit-first-read");
            caller.setDaemon(true);
            caller.start();
            // 确保 caller 已进入 readerThread.join(timeout)
            Thread.sleep(300);
            caller.interrupt();
            // 修复后中断分支会调 close()(含 killTree + waitFor(3s)),比单纯抛异常慢;
            // 必须等它真正收尾,否则第二次 receiveLine 还在抢 receiveLine 的 synchronized 锁。
            caller.join(TimeUnit.SECONDS.toMillis(12));
            assertFalse(caller.isAlive(), "第一次 receiveLine 必须收尾(含关流)后返回");

            assertNotNull(first.get(), "中断应产生 IOException");
            assertTrue(first.get().getMessage().contains("被中断"),
                    "第一次应报被中断,实际: " + first.get().getMessage());

            // 第二次用干净线程(无中断标志):修复后必须立即报"已失效"
            AtomicReference<IOException> second = new AtomicReference<>();
            Thread next = new Thread(() -> {
                try {
                    transport.receiveLine();
                } catch (IOException e) {
                    second.set(e);
                }
            }, "audit-second-read");
            next.setDaemon(true);
            next.start();
            next.join(1500);

            assertFalse(next.isAlive(),
                    "第二次 receiveLine 必须快速返回;缺陷态会再起一个读线程并等满一个超时周期");
            assertNotNull(second.get(), "第二次必须抛 IOException");
            assertTrue(second.get().getMessage().contains("已失效"),
                    "通道必须在中断时标记失效(缺陷态会报超时/被中断): " + second.get().getMessage());
        } finally {
            closeQuietly(t);
        }
    }

    /** 8.2 回归保护:读线程阻塞期间 close() 必须及时返回,不能把取消路径一起拖死。 */
    @Test
    void closeOnPendingReadReturnsPromptly() throws Exception {
        StdioTransport t = null;
        try {
            final StdioTransport transport = new StdioTransport(silentCommand(), env(), null);
            t = transport;
            Thread reader = new Thread(() -> {
                try {
                    transport.receiveLine();
                } catch (IOException ignored) {
                    // 关流后读线程应退出
                }
            }, "audit-close-reader");
            reader.setDaemon(true);
            reader.start();
            Thread.sleep(300);

            long started = System.nanoTime();
            t.close();
            long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
            assertTrue(elapsedMs < 3000,
                    "close() 不应因抢 BufferedReader 内部锁而挂起,实际 " + elapsedMs + "ms");
            reader.join(3000);
            assertFalse(reader.isAlive(), "进程被杀/流关闭后,阻塞中的读线程应被唤醒并退出");
        } finally {
            closeQuietly(t);
        }
    }
}
