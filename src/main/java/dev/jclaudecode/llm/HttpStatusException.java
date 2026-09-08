package dev.jclaudecode.llm;

import java.io.IOException;
import java.util.Map;

/**
 * HTTP 状态码异常(notes/32 D1 / ADR-002 更新):
 * 承载 statusCode + 响应头(含 Retry-After) + 截断后的 error body,
 * 替代旧的"状态码拼进 IOException message"隐式契约。
 * <p>WithRetry.shouldRetry 可用结构化字段判定重试(不再依赖字符串匹配)。
 */
public final class HttpStatusException extends IOException {

    private static final long serialVersionUID = 1L;

    private final int statusCode;
    private final Map<String, String> headers;
    private final String body;

    public HttpStatusException(int statusCode, Map<String, String> headers, String body) {
        super("HTTP " + statusCode + ": " + body);
        this.statusCode = statusCode;
        this.headers = headers == null ? Map.of() : headers;
        this.body = body == null ? "" : body;
    }

    public int statusCode() {
        return statusCode;
    }

    /** 从响应头中取值(大小写不敏感);不存在时返回 null。 */
    public String header(String name) {
        return headers.get(name.toLowerCase());
    }

    public Map<String, String> headers() {
        return headers;
    }

    public String body() {
        return body;
    }
}
