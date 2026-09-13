package dev.jclaudecode.llm;

import java.net.http.HttpResponse;

/**
 * 校验 200 响应确实是 SSE(审查 §2.13,round 491)。
 *
 * <p>Anthropic 与 OpenAI 兼容两条链路要做同一件事:确认拿到的不是网关/代理的
 * HTML 拦截页。各写一份迟早漂移,而这类守卫"漏改一处就等于没设",
 * 故集中一处、两处调用。
 */
final class EventStreamGuard {

    private EventStreamGuard() {
    }

    /**
     * 200 响应的 {@code Content-Type} 必须是 {@code text/event-stream}。
     *
     * <p>未给 Content-Type 时不阻断:部分自建网关确实省略该头,此时交给下游的
     * 流完成度检测兜底(它会发现终止哨兵缺失)。宁可漏拦一个怪网关,
     * 也不要因为一个缺失的头把正常链路打死。
     *
     * @param response 已拿到状态码的响应
     * @throws StreamIncompleteException Content-Type 明确不是 SSE
     */
    static void requireEventStream(HttpResponse<?> response) throws StreamIncompleteException {
        String ct = response.headers().firstValue("content-type").orElse("");
        if (ct.isBlank()) {
            return;
        }
        if (!ct.toLowerCase(java.util.Locale.ROOT).contains("text/event-stream")) {
            throw new StreamIncompleteException(
                    "响应 Content-Type 为 '" + ct + "' 而非 text/event-stream —— "
                            + "大概率是网关/代理返回的登录页或拦截页,不是模型响应。");
        }
    }
}
