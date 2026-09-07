package dev.jclaudecode.llm;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * WithRetry 结构化重试测试(notes/32 / round 30):
 * - 429/529 可重试;401/403/422 不可重试;500-504 重试(最多2次);408 重试
 * - Retry-After 头解析(秒/毫秒两种格式)
 * - 网络错误(超时/连接重置)可重试
 * - 超过 MAX_ATTEMPTS 放弃
 */
class WithRetryTest {

    @Test
    void rateLimit429Retries() {
        IOException e = new HttpStatusException(429, java.util.Map.of("retry-after", "500"), "rate limited");
        long d1 = WithRetry.shouldRetry(e, 0);
        assertTrue(d1 >= 0, "429 首次应重试");
        long d2 = WithRetry.shouldRetry(e, 1);
        assertTrue(d2 >= 0, "429 第二次应重试");
        long d3 = WithRetry.shouldRetry(e, 2);
        assertTrue(d3 >= 0, "429 第三次应重试");
    }

    @Test
    void overloaded529Retries() {
        IOException e = new HttpStatusException(529, java.util.Map.of(), "overloaded");
        long d = WithRetry.shouldRetry(e, 0);
        assertTrue(d >= 0, "529 应重试");
    }

    @Test
    void serverError500RetriesUpToTwice() {
        IOException e = new HttpStatusException(500, java.util.Map.of(), "internal error");
        long d0 = WithRetry.shouldRetry(e, 0);
        long d1 = WithRetry.shouldRetry(e, 1);
        long d2 = WithRetry.shouldRetry(e, 2); // 第三次(>=2次重试)放弃
        assertTrue(d0 >= 0, "500 首次应重试");
        assertTrue(d1 >= 0, "500 第二次应重试");
        assertTrue(d2 < 0, "500 第三次应放弃");
    }

    @Test
    void gatewayErrors502503504Retries() {
        for (int status : new int[]{502, 503, 504}) {
            IOException e = new HttpStatusException(status, java.util.Map.of(), "gateway");
            assertTrue(WithRetry.shouldRetry(e, 0) >= 0, status + " 应重试");
        }
    }

    @Test
    void requestTimeout408Retries() {
        IOException e = new HttpStatusException(408, java.util.Map.of(), "timeout");
        assertTrue(WithRetry.shouldRetry(e, 0) >= 0, "408 应重试");
    }

    @Test
    void clientError401403422NoRetry() {
        for (int status : new int[]{401, 403, 422}) {
            IOException e = new HttpStatusException(status, java.util.Map.of(), "client error");
            assertTrue(WithRetry.shouldRetry(e, 0) < 0, status + " 不应重试");
        }
    }

    @Test
    void retryAfterHeaderParsed() {
        // 秒数格式
        IOException e1 = new HttpStatusException(429, java.util.Map.of("retry-after", "3"), "slow down");
        long d1 = WithRetry.shouldRetry(e1, 0);
        assertEquals(3000, d1, "retry-after=3(秒) → 3000ms");

        // 毫秒格式(值>86400 视为毫秒)
        IOException e2 = new HttpStatusException(429, java.util.Map.of("retry-after", "90000"), "slow down");
        long d2 = WithRetry.shouldRetry(e2, 0);
        assertEquals(90000, d2, "retry-after=90000(毫秒,>86400) → 90000ms");
    }

    @Test
    void networkErrorRetries() {
        IOException e1 = new IOException("Connection timed out");
        assertTrue(WithRetry.shouldRetry(e1, 0) >= 0, "超时应重试");
        IOException e2 = new IOException("Connection reset by peer");
        assertTrue(WithRetry.shouldRetry(e2, 0) >= 0, "连接重置应重试");
        IOException e3 = new IOException("Network unreachable");
        assertTrue(WithRetry.shouldRetry(e3, 0) < 0, "其他网络错误不应重试");
    }

    @Test
    void maxAttemptsExhausted() {
        IOException e = new HttpStatusException(429, java.util.Map.of(), "rate limit");
        assertTrue(WithRetry.shouldRetry(e, WithRetry.MAX_ATTEMPTS) < 0, "超限直接放弃");
    }

    @Test
    void parseRetryAfterHandlesNullAndBlank() {
        assertEquals(-1, WithRetry.parseRetryAfter(null));
        assertEquals(-1, WithRetry.parseRetryAfter(""));
        assertEquals(-1, WithRetry.parseRetryAfter("  "));
    }

    @Test
    void computeDelayNeverExceedsMax() {
        for (int a = 0; a < 20; a++) {
            long d = WithRetry.shouldRetry(new HttpStatusException(429, java.util.Map.of(), ""), a);
            if (d < 0) break;
            assertTrue(d <= WithRetry.MAX_DELAY_MS, "attempt=" + a + " delay=" + d);
        }
    }
}
