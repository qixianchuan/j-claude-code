package dev.jclaudecode.llm;

import dev.jclaudecode.net.ResponseBodyTooLargeException;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * WithRetry 结构化重试测试(notes/32 / round 30):
 * - 429/529 可重试;401/403/422 不可重试;500-504 重试(最多2次);408 重试
 * - Retry-After 头解析(RFC 7231:秒数/HTTP 日期,结果夹断到 MAX_DELAY_MS)
 * - 网络错误(超时/连接重置)可重试
 * - 超过 MAX_ATTEMPTS 放弃
 */
class WithRetryTest {

    /** R491(审查 §2.13):流未正常结束(截断 / 网关非 SSE 响应)必须可重试。 */
    @Test
    void streamIncompleteIsRetryable() {
        long delay = WithRetry.shouldRetry(new StreamIncompleteException("未收到 message_stop"), 0);
        assertTrue(delay >= 0, "流截断是瞬时/环境性故障,应退避重试而不是直接把失败抛给用户");
        assertEquals(-1,
                WithRetry.shouldRetry(new StreamIncompleteException("x"), WithRetry.MAX_ATTEMPTS),
                "达到最大尝试次数后必须放弃,避免无限重试网关拦截页");
    }

    @Test
    void retryableExceptionsAreRecognizedByType() {
        // R454(G81):判定按异常类型驱动——Windows/本地化 Locale 的报错文案不可依赖
        long delay = WithRetry.shouldRetryNetwork(new java.net.SocketTimeoutException("any-locale-text"), 1);
        assertTrue(delay >= 0, "SocketTimeoutException 应重试(不依赖文案)");
        assertTrue(WithRetry.shouldRetryNetwork(new java.net.ConnectException("refused"), 1) >= 0,
                "ConnectException 应重试");
        assertTrue(WithRetry.shouldRetryNetwork(new java.net.SocketException("reset"), 1) >= 0,
                "SocketException 应重试");
        assertEquals(-1L, WithRetry.shouldRetryNetwork(
                new java.io.IOException("完全无关的本地化文案"), 1),
                "无关 IOException 且文案不匹配 → 不重试");
    }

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

        // RFC 7231:数值一律按秒。90000 秒 = 90_000_000ms,超上限应被夹断到 MAX_DELAY_MS。
        // (旧实现把 >86400 的值误判为"毫秒格式"原样返回 90000,是已实测确认的错误行为,此处断言已修正)
        IOException e2 = new HttpStatusException(429, java.util.Map.of("retry-after", "90000"), "slow down");
        long d2 = WithRetry.shouldRetry(e2, 0);
        assertEquals(WithRetry.MAX_DELAY_MS, d2, "retry-after=90000(秒) → 90_000_000ms 夹断到上限");
    }

    @Test
    void retryAfterProbeCase30000IsSecondsAndClamped() {
        // 探针复现案例:某些网关发的是毫秒语义的 "30000"(实为 30s)。旧启发式把它当秒
        // 解析成 30,000,000ms(8.3 小时)且不夹断;按 RFC 7231 一律按秒解析后仍超上限,
        // 必须夹断到 MAX_DELAY_MS,不允许超长休眠。
        assertEquals(WithRetry.MAX_DELAY_MS, WithRetry.parseRetryAfter("30000"),
                "数值一律按秒 ×1000,再夹断到 MAX_DELAY_MS");
    }

    @Test
    void parseRetryAfterHttpDate() {
        DateTimeFormatter fmt = DateTimeFormatter.RFC_1123_DATE_TIME;
        // 未来 120 秒 → 差值 120_000ms > 上限,夹断
        String future = fmt.format(ZonedDateTime.now(ZoneOffset.UTC).plusSeconds(120));
        assertEquals(WithRetry.MAX_DELAY_MS, WithRetry.parseRetryAfter(future), "未来日期差值应夹断到上限");
        // 未来 2 秒 → 差值落在 (0, 2000] 内(格式化与解析之间有毫秒级耗散,不断言精确值)
        String soon = fmt.format(ZonedDateTime.now(ZoneOffset.UTC).plusSeconds(2));
        long d = WithRetry.parseRetryAfter(soon);
        assertTrue(d > 0 && d <= 2000, "未来 2 秒应解析为 0<d<=2000ms,实际 " + d);
        // 已过期 → -1(调用方用指数退避兜底)
        String past = fmt.format(ZonedDateTime.now(ZoneOffset.UTC).minusSeconds(60));
        assertEquals(-1, WithRetry.parseRetryAfter(past), "过期日期应返回 -1");
        // 非数字非日期 → -1
        assertEquals(-1, WithRetry.parseRetryAfter("next tuesday"));
        // 负数(RFC 要求非负)→ -1
        assertEquals(-1, WithRetry.parseRetryAfter("-5"));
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

    /**
     * 批次 7 附录 B 发现 4:响应体超限时重试毫无意义(重发多少次都会再超限)。
     * 当前"不重试"只是偶然 —— 顶层是普通 IOException 且消息恰好不含重试关键词。
     * 若将来有人 unwrap cause、或外层把异常消息写成 "Connection reset by peer",
     * shouldRetryNetwork 就会误判为可重试。这里把「marker 一律不重试」钉成契约。
     */
    @Test
    void oversizedResponseBodyMarkerNeverRetriesEvenIfMessageLooksLikeNetworkError() {
        ResponseBodyTooLargeException marker =
                new ResponseBodyTooLargeException(5_000_000L, 4L * 1024 * 1024);
        assertEquals(-1, WithRetry.shouldRetry(marker, 0), "裸 marker 不得重试");
        assertEquals(-1, WithRetry.shouldRetry(new IOException(marker), 0),
                "包装一层 IOException 也不得重试");
        assertEquals(-1, WithRetry.shouldRetry(
                        new IOException("Connection reset by peer", marker), 0),
                "消息像网络错误、但 cause 是超限 marker 时仍不得重试");
        assertEquals(-1, WithRetry.shouldRetry(
                        new IOException("timed out", marker), 1),
                "任意 attempt 都不得重试");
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
