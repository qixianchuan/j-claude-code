package dev.jclaudecode.llm;

import java.io.IOException;

/**
 * SSE 流内错误异常(round 400,闭合外部 review P1「SSE error 帧重试意图失效」)。
 *
 * <p><b>要解决的问题</b>:Anthropic 的 {@code error} 帧({@code overloaded_error} /
 * {@code rate_limit_error})此前被包装成一条纯文本 {@link IOException}——
 * 消息形如 {@code "Anthropic SSE error: [overloaded_error] …"}。而
 * {@link WithRetry#shouldRetry} 对「非 {@link HttpStatusException} 的 IOException」
 * 只做**网络关键词匹配**(timed out / Connection reset / EPIPE),这条消息一个都不含,
 * 于是判定为"不可重试"。
 *
 * <p>后果极具反讽:HTTP 层 529 会被正确退避重试,但同一件事以 SSE 帧形式送达时
 * **恰是最该退避重试的错误反而一次都不重试**,直接把失败抛给用户。
 *
 * <p><b>修法</b>:把"可重试性"与"退避依据"从消息串里提出来,做成结构化字段,
 * 让 {@link WithRetry} 走与 {@link HttpStatusException} 同一套判定。错误类型到
 * HTTP 语义的映射(Anthropic 官方口径):
 * <ul>
 *   <li>{@code overloaded_error} → 529(过载,应退避重试)</li>
 *   <li>{@code rate_limit_error} → 429(限流,应退避重试,尊重 Retry-After)</li>
 *   <li>{@code api_error} → 500(服务端内部错误,保守重试)</li>
 *   <li>{@code server_error} / {@code internal_error} / {@code internal_server_error}(OpenAI 兼容端点,
 *       DeepSeek/自建网关常见)→ 500;外部 review P1「error type 映射不对称」补齐,最该重试</li>
 *   <li>{@code invalid_request_error} → 400(客户端请求非法,OpenAI 端点到 4xx)</li>
 *   <li>其余(如 {@code authentication_error} / {@code permission_error})= 4xx 客户端错误,不重试</li>
 * </ul>
 *
 * <p>刻意<b>不</b>继承 {@link HttpStatusException}:那个类的语义是"HTTP 响应本身是错误状态码",
 * 而这里是"HTTP 200 但流里推了一个错误帧"。混用会让日志与判定都失真——
 * 明明是 200 却报"HTTP 529"会把人带偏。故平级新建,由 {@link WithRetry} 并列认这两者。
 */
public final class SseStreamException extends IOException {

    private static final long serialVersionUID = 1L;

    /** SSE {@code error.type} 原文(如 {@code overloaded_error});未知时为 {@code "unknown"}。 */
    private final String errorType;
    /** 映射出的等效 HTTP 状态码(供人工判读与日志;判定仍以 {@link #retryable()} 为准)。 */
    private final int equivalentStatus;

    /**
     * @param errorType   SSE error 帧的 {@code error.type}
     * @param errorMessage SSE error 帧的 {@code error.message}
     */
    public SseStreamException(String errorType, String errorMessage) {
        super("SSE error: [" + normalize(errorType) + "] " + normalize(errorMessage));
        this.errorType = normalize(errorType);
        this.equivalentStatus = equivalentStatus(this.errorType);
    }

    /**
     * 该错误是否值得退避重试。
     *
     * <p>只对"服务端暂时性故障"为真:过载 / 限流 / 服务端内部错误。
     * 客户端类错误(请求非法、鉴权失败)重试一万次也是同样的结果,只会多烧钱。
     *
     * @return 可重试返回 {@code true}
     */
    public boolean retryable() {
        return equivalentStatus == 429 || equivalentStatus == 529 || equivalentStatus == 500;
    }

    public String errorType() {
        return errorType;
    }

    public int equivalentStatus() {
        return equivalentStatus;
    }

    /**
     * 把 Anthropic 的 SSE 错误类型映射为等效 HTTP 状态码(仅用于判定与展示)。
     *
     * @param type SSE error.type;null/空视为未知
     * @return 等效状态码;未知类型返回 500 之外的保守值——这里取 0 表示"不重试"
     */
    static int equivalentStatus(String type) {
        if (type == null) {
            return 0;
        }
        return switch (type) {
            case "overloaded_error" -> 529;
            case "rate_limit_error" -> 429; // OpenAI 兼容端点同样用该 type 表限流
            case "api_error" -> 500;
            // OpenAI 兼容端点(DeepSeek/自建网关)常见 type(外部 review P1「error type 映射不对称」):
            // 语义上等价 HTTP 500 —— 服务端瞬时故障,最该退避重试。此前漏映射落到 default→0,
            // retryable()=false,恰恰最该重试的反而一次都不重试。
            case "server_error", "internal_error", "internal_server_error" -> 500;
            // OpenAI 式请求非法:语义=HTTP 400,不可重试(重试一万次同样结果)
            case "invalid_request_error" -> 400;
            // 其余:authentication_error / permission_error / not_found_error 等
            // 都是客户端侧问题,重试无意义
            default -> 0;
        };
    }

    private static String normalize(String value) {
        return value == null || value.isBlank() ? "unknown" : value;
    }
}
