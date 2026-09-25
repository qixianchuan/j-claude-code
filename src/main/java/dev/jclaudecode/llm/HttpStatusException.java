package dev.jclaudecode.llm;

import java.io.IOException;
import java.util.HashMap;
import java.util.Locale;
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
    /**
     * 响应头。
     *
     * <p>R498:字段类型用 {@link HashMap} 而不是 {@code Map} —— 本类是
     * {@link java.io.Serializable}({@code IOException} 的子孙),而 {@code Map} 接口、
     * {@code Map.of()} 的返回值都不是可序列化类型,{@code -Xlint:all} 会报
     * "可序列化类的非瞬时实例字段用不可序列化类型声明"。
     * 换成 HashMap 既让"可序列化"这个声明成立(不再自相矛盾),也顺手做了<b>防御性拷贝</b>:
     * 调用方之后改动自己那张 map 不会再影响已经抛出去的异常(异常是要被日志与重试逻辑
     * 长期持有的,不该随调用方的后续写入而变)。
     */
    private final HashMap<String, String> headers;
    private final String body;

    public HttpStatusException(int statusCode, Map<String, String> headers, String body) {
        super("HTTP " + statusCode + ": " + body);
        this.statusCode = statusCode;
        this.headers = headers == null ? new HashMap<>() : new HashMap<>(headers);
        this.body = body == null ? "" : body;
    }

    public int statusCode() {
        return statusCode;
    }

    /** 从响应头中取值(大小写不敏感);不存在时返回 null。 */
    public String header(String name) {
        return headers.get(name.toLowerCase(Locale.ROOT));
    }

    public Map<String, String> headers() {
        return headers;
    }

    public String body() {
        return body;
    }
}
