package dev.jclaudecode.llm;

import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** WithRetry 重试判定与退避计算测试(notes/08:429 限流实测触发)。 */
class WithRetryTest {

    private static IOException err(String msg) {
        return new IOException(msg);
    }

    @Test
    void retriesOn429RateLimit() {
        assertTrue(WithRetry.shouldRetry(err("OpenAI 兼容 API 错误 429: Server is busy"), 0) >= 0);
        assertTrue(WithRetry.shouldRetry(err("rate_limit exceeded"), 1) >= 0);
        assertTrue(WithRetry.shouldRetry(err("Server is busy, please try again later"), 2) >= 0);
    }

    @Test
    void retriesOn529Overload() {
        assertTrue(WithRetry.shouldRetry(err("529 overloaded"), 0) >= 0);
        assertTrue(WithRetry.shouldRetry(err("overloaded upstream"), 1) >= 0);
    }

    @Test
    void retriesOnNetworkErrors() {
        assertTrue(WithRetry.shouldRetry(err("timed out after 30s"), 0) >= 0);
        assertTrue(WithRetry.shouldRetry(err("Connection reset by peer"), 1) >= 0);
        assertTrue(WithRetry.shouldRetry(err("connection error"), 0) >= 0);
        assertTrue(WithRetry.shouldRetry(err("broken pipe EPIPE"), 2) >= 0);
    }

    @Test
    void doesNotRetryOnOtherErrors() {
        assertEquals(-1, WithRetry.shouldRetry(err("401 unauthorized"), 0));
        assertEquals(-1, WithRetry.shouldRetry(err("invalid request"), 1));
        assertEquals(-1, WithRetry.shouldRetry(new IOException(), 0));
    }

    @Test
    void stopsAfterMaxAttempts() {
        assertEquals(-1, WithRetry.shouldRetry(err("429 rate limit"), WithRetry.MAX_ATTEMPTS));
    }

    @Test
    void delayGrowsExponentiallyWithinBounds() {
        long a0 = WithRetry.shouldRetry(err("429 rate limit"), 0);
        long a1 = WithRetry.shouldRetry(err("429 rate limit"), 1);
        // 指数增长:attempt1 的基准是 attempt0 的两倍(jitter ±25% 内仍应更大)
        assertTrue(a0 >= 0 && a0 <= WithRetry.MAX_DELAY_MS);
        assertTrue(a1 >= a0, "延迟应随尝试次数增长,a0=" + a0 + " a1=" + a1);
        // MAX_ATTEMPTS=3 → attempt=2 是最后一次可重试(attempt>=3 返回 -1)
        long a2 = WithRetry.shouldRetry(err("429 rate limit"), 2);
        assertTrue(a2 >= a1, "a2 应继续增长,a1=" + a1 + " a2=" + a2);
    }

    @Test
    void doesNotRetryBeyondMaxAttempts() {
        for (int attempt = WithRetry.MAX_ATTEMPTS; attempt <= WithRetry.MAX_ATTEMPTS + 3; attempt++) {
            assertEquals(-1, WithRetry.shouldRetry(err("429 rate limit"), attempt), "attempt=" + attempt);
            assertEquals(-1, WithRetry.shouldRetry(err("529 overloaded"), attempt), "attempt=" + attempt);
            assertEquals(-1, WithRetry.shouldRetry(err("timed out"), attempt), "attempt=" + attempt);
        }
    }

    /**
     * 各档基准 1000/2000/4000,jitter ±25% → 取值区间 [750,1250]/[1500,2500]/[3000,5000],
     * 区间互不重叠,所以即便带随机 jitter,档位之间的严格递增关系也是确定的(非概率断言)。
     */
    @Test
    void delayGrowsWithAttempts() {
        for (int i = 0; i < 20; i++) {
            long a0 = WithRetry.shouldRetry(err("429 rate limit"), 0);
            long a1 = WithRetry.shouldRetry(err("429 rate limit"), 1);
            long a2 = WithRetry.shouldRetry(err("429 rate limit"), 2);
            assertTrue(a1 > a0, "attempt1 应严格大于 attempt0:a0=" + a0 + " a1=" + a1);
            assertTrue(a2 > a1, "attempt2 应严格大于 attempt1:a1=" + a1 + " a2=" + a2);
            assertTrue(a2 <= WithRetry.MAX_DELAY_MS, "延迟不应超过上限:" + a2);
        }
    }

    @Test
    void sleepPropagatesInterrupt() {
        // Thread.sleep 在中断标记已置位时立即抛 InterruptedException 并清除标记,
        // WithRetry.sleep 直接透传该异常(尊重用户中断,不上吞)。
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedException.class, () -> WithRetry.sleep(1));
        } finally {
            Thread.interrupted(); // 清掉可能残留的标记,避免污染后续测试
        }
        assertFalse(Thread.currentThread().isInterrupted(), "异常抛出后中断标记已被清除");
    }

    @Test
    void sleepReturnsNormallyWhenNotInterrupted() throws Exception {
        WithRetry.sleep(1); // 不抛异常即为通过(远低于 100ms)
    }
}
