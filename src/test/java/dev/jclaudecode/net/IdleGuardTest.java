package dev.jclaudecode.net;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/**
 * SSE 空闲看门狗(notes/335):卡住的流要能被关掉并留下"是超时"的痕迹,
 * 持续有数据的流绝不能被误伤。
 */
class IdleGuardTest {

    /** 永不来数据、被 close 时唤醒并抛 IOException 的流(模拟网关卡在中途)。 */
    static final class StuckStream extends InputStream {

        private final Object lock = new Object();
        private volatile boolean closed;

        @Override
        public int read() throws IOException {
            synchronized (lock) {
                try {
                    lock.wait();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("被打断");
                }
            }
            if (closed) {
                throw new IOException("流已关闭");
            }
            return -1;
        }

        @Override
        public void close() {
            closed = true;
            synchronized (lock) {
                lock.notifyAll();
            }
        }
    }

    /** 每隔 intervalMs 吐一个字节的流(模拟正常 SSE 心跳)。 */
    static final class DripStream extends InputStream {

        private final long intervalMs;
        private int produced;

        DripStream(long intervalMs) {
            this.intervalMs = intervalMs;
        }

        @Override
        public int read() {
            if (produced++ > 1_000_000) {
                return -1;
            }
            try {
                Thread.sleep(intervalMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return -1;
            }
            return 'x';
        }
    }

    @Test
    void disabledWhenIdleNotPositive() {
        InputStream raw = new StuckStream();
        assertSame(raw, IdleGuard.wrap(raw, 0), "idle<=0 应原样返回,零开销");
        assertSame(raw, IdleGuard.wrap(raw, -1));
        assertFalse(IdleGuard.wasIdleClosed(raw));
    }

    @Test
    void closesStuckStreamAndMarksTimeout() {
        InputStream in = IdleGuard.wrap(new StuckStream(), 300);

        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            IOException e = assertThrows(IOException.class, in::read,
                    "卡住的流必须被打断,而不是永久挂死");
            assertTrue(e.getMessage().contains("关闭"), "实际: " + e.getMessage());
        });
        assertTrue(IdleGuard.wasIdleClosed(in), "调用方要能据此翻译成明确的超时文案");
    }

    @Test
    void doesNotTouchActiveStream() throws Exception {
        // R516:滴流 100ms / 阈值 5000ms = 50 倍裕度(此前 120/1200 只有 10 倍,
        // 双会话并发重负载下单次滴流被拉长越过阈值,出现过"活跃流被误杀"的
        // 负载性 flake —— 断言语义不变,裕度加宽)
        InputStream in = IdleGuard.wrap(new DripStream(100), 5_000);
        long deadline = System.nanoTime() + 1_500_000_000L;
        while (System.nanoTime() < deadline) {
            assertEquals('x', in.read(), "持续有数据时不应被打断");
        }
        assertFalse(IdleGuard.wasIdleClosed(in), "活跃流被误杀了");
        in.close();
    }

    @Test
    void watchdogExitsAfterNormalClose() throws Exception {
        InputStream in = IdleGuard.wrap(new StuckStream(), 60_000);
        in.close();
        // 关流后看门狗应自行退出;这里只验证不抛异常且状态正确(线程数不做断言,避免脆弱)
        assertFalse(IdleGuard.wasIdleClosed(in), "正常关闭不算超时");
    }

    // ---- 取消感知变体（第 11 批，OPEN-ITEMS §1.2）----

    @Test
    void cancelCheckClosesStuckStreamAndMarksCancelled() {
        InputStream in = IdleGuard.wrap(new StuckStream(), 60_000, () -> true);
        assertTimeoutPreemptively(Duration.ofSeconds(10), () ->
                assertThrows(IOException.class, in::read, "取消命中必须从外部关流唤醒阻塞的读"));
        assertTrue(IdleGuard.wasCancelledClosed(in), "应标记为取消关闭");
        assertFalse(IdleGuard.wasIdleClosed(in), "取消关闭不能被误记为空闲超时");
    }

    @Test
    void cancelCheckWorksEvenWhenIdleTimeoutDisabled() {
        InputStream in = IdleGuard.wrap(new StuckStream(), 0, () -> true);
        assertTimeoutPreemptively(Duration.ofSeconds(10), () ->
                assertThrows(IOException.class, in::read,
                        "idle<=0 只关空闲超时,不能连取消关流一起关掉"));
        assertTrue(IdleGuard.wasCancelledClosed(in));
        assertFalse(IdleGuard.wasIdleClosed(in));
    }

    @Test
    void idleTimeoutStillFiresWhenCancelWatchEnabledButNotCancelled() {
        InputStream in = IdleGuard.wrap(new StuckStream(), 300, () -> false);
        assertTimeoutPreemptively(Duration.ofSeconds(10), () ->
                assertThrows(IOException.class, in::read));
        assertTrue(IdleGuard.wasIdleClosed(in), "取消未命中时,空闲超时仍按原口径生效");
        assertFalse(IdleGuard.wasCancelledClosed(in));
    }
}
