package dev.jclaudecode.llm;

import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
}
