package dev.jclaudecode.llm;

import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;

/**
 * SSE 流内错误帧的结构化重试判定(round 400,闭合外部 review P1
 * 「SSE error 帧重试意图失效」)。
 *
 * <p><b>回归背景</b>:改造前 {@code AnthropicProvider.consumeSse} 把 error 帧抛成一条
 * 纯文本 {@code IOException}("Anthropic SSE error: [overloaded_error] …"),
 * 而 {@link WithRetry} 对非 {@code HttpStatusException} 只做网络关键词匹配,
 * 该消息一个关键词都不含 → 判定不可重试。结果:同一个过载错误,
 * 走 HTTP 529 会退避重试,走 SSE 帧却一次都不重试。
 *
 * <p>本测试锁死"SSE 帧的可重试性与等效 HTTP 码位一致"这条不变量。
 */
class SseStreamExceptionTest {

    @Test
    void overloadedMapsTo529AndRetries() {
        SseStreamException e = new SseStreamException("overloaded_error", "Overloaded");
        assertEquals(529, e.equivalentStatus());
        assertTrue(e.retryable());
        assertTrue(WithRetry.shouldRetry(e, 0) >= 0, "overloaded_error 必须可重试");
    }

    @Test
    void rateLimitMapsTo429AndRetries() {
        SseStreamException e = new SseStreamException("rate_limit_error", "slow down");
        assertEquals(429, e.equivalentStatus());
        assertTrue(WithRetry.shouldRetry(e, 0) >= 0, "rate_limit_error 必须可重试");
    }

    @Test
    void apiErrorMapsTo500AndRetries() {
        SseStreamException e = new SseStreamException("api_error", "internal");
        assertEquals(500, e.equivalentStatus());
        assertTrue(WithRetry.shouldRetry(e, 0) >= 0, "api_error 应可重试");
    }

    /**
     * 外部 review P1:OpenAI 兼容端点(DeepSeek/自建网关)的 server_error 系 type
     * 此前漏映射落到 default→0 → retryable()=false,最该退避重试的反而一次都不重试。
     */
    @Test
    void openAiServerErrorTypesMapTo500AndRetry() {
        for (String type : new String[]{"server_error", "internal_error", "internal_server_error"}) {
            SseStreamException e = new SseStreamException(type, "server hiccup");
            assertEquals(500, e.equivalentStatus(), type + " 应映射为 500");
            assertTrue(WithRetry.shouldRetry(e, 0) >= 0, type + " 必须可重试");
        }
    }

    /** OpenAI 式 invalid_request_error:语义=400,不可重试(客户端请求非法)。 */
    @Test
    void openAiInvalidRequestIsClientError() {
        SseStreamException e = new SseStreamException("invalid_request_error", "bad json");
        assertEquals(400, e.equivalentStatus());
        assertFalse(e.retryable());
        assertEquals(-1, WithRetry.shouldRetry(e, 0));
    }

    /**
     * 反向断言:客户端类错误绝不能重试——重试一万次也是同样结果,只会多烧钱。
     */
    @Test
    void clientErrorsDoNotRetry() {
        for (String type : new String[]{"invalid_request_error", "authentication_error",
                "permission_error", "not_found_error"}) {
            SseStreamException e = new SseStreamException(type, "client side");
            assertFalse(e.retryable(), type + " 不应可重试");
            assertEquals(-1, WithRetry.shouldRetry(e, 0), type + " 必须判定为不重试");
        }
    }

    @Test
    void unknownAndNullTypeAreNotRetryable() {
        assertEquals(0, new SseStreamException(null, null).equivalentStatus());
        assertFalse(new SseStreamException(null, null).retryable());
        assertFalse(new SseStreamException("", "").retryable());
        assertEquals("unknown", new SseStreamException(null, null).errorType());
    }

    /**
     * 与 {@link HttpStatusException} 的等效性:同一语义的两条路径必须给出同样的可重试判定,
     * 否则就会出现"换个传输方式行为就变了"的分裂。
     */
    @Test
    void equivalentStatusParityWithHttpStatusException() {
        for (String[] pair : new String[][]{
                {"overloaded_error", "529"}, {"rate_limit_error", "429"}, {"api_error", "500"}}) {
            int httpCode = Integer.parseInt(pair[1]);
            SseStreamException sse = new SseStreamException(pair[0], "m");
            IOException http = new HttpStatusException(httpCode, java.util.Map.of(), "m");
            assertEquals(sse.equivalentStatus(), httpCode);
            assertEquals(WithRetry.shouldRetry(http, 0) >= 0, WithRetry.shouldRetry(sse, 0) >= 0,
                    pair[0] + " 与 HTTP " + httpCode + " 的可重试判定必须一致");
        }
    }

    /**
     * 超过最大尝试次数后一律不重试(与既有 WithRetry 语义一致)。
     */
    @Test
    void exhaustedAttemptsStopRetrying() {
        SseStreamException e = new SseStreamException("overloaded_error", "Overloaded");
        assertEquals(-1, WithRetry.shouldRetry(e, WithRetry.MAX_ATTEMPTS));
    }

    @Test
    void messageCarriesTypeAndText() {
        SseStreamException e = new SseStreamException("overloaded_error", "Overloaded");
        assertTrue(e.getMessage().contains("overloaded_error"));
        assertTrue(e.getMessage().contains("Overloaded"));
    }
}
