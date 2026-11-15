package dev.jclaudecode.llm;

import dev.jclaudecode.net.ResponseBodyTooLargeException;

import java.io.IOException;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Random;

/**
 * API 重试工具(notes/32):重写为结构化判定(不再依赖消息串匹配)。
 *
 * <p>判定依据:优先用 {@link HttpStatusException} 的 statusCode + error.type,
 * 其次对纯 IOException(网络层)做重试。
 * <p>指数退避:{@code delay = BASE * 2^attempt + jitter},上限 {@link #MAX_DELAY_MS}。
 * <p>支持 {@code Retry-After} 响应头(notes/32 D6):秒数或 HTTP 日期格式。
 */
public final class WithRetry {

    /** 首次重试的基准延迟(ms);第 attempt 次为 {@code BASE * 2^attempt}。 */
    public static final long BASE_DELAY_MS = 1000;
    /** 退避上限(ms)。 */
    public static final long MAX_DELAY_MS = 30_000;
    /** 最大尝试次数(含首次调用):attempt 从 0 计,达到该值即不再重试。 */
    public static final int MAX_ATTEMPTS = 3;

    private static final Random RNG = new Random();

    private WithRetry() {
    }

    /**
     * 判断给定异常是否值得重试,并顺带算出应等待的退避时长。
     *
     * <p>优先使用 {@link HttpStatusException}:statusCode + error.type 决定可重试性,
     * {@code Retry-After} 头指定退避(秒数/日期);超时则用指数退避兜底。
     * <p>SSE 流内的 error 帧走 {@link SseStreamException}(round 400):它自带可重试标记,
     * 避免"HTTP 529 会重试、同一件事走 SSE 帧却不重试"的分裂行为。
     * <p>非上述两者的 IOException(网络超时/连接重置)走兜底重试。
     *
     * @param error   异常;null → 不重试
     * @param attempt 已尝试次数,从 0 起算;{@code >= MAX_ATTEMPTS} 时放弃
     * @return 应等待的毫秒数(>=0);<b>返回 -1 表示不该重试</b>
     */
    public static long shouldRetry(IOException error, int attempt) {
        if (error == null || attempt >= MAX_ATTEMPTS) {
            return -1;
        }
        // 响应体超限是确定性失败:重发多少次都会再超限,重试只会放大流量与延迟。
        // marker 可能被 HttpClient 解包后埋在 cause 链里、外层消息也可能恰好长得像
        // 网络错误("Connection reset" 等),故在其它判定之前先按类型短路 —— 把
        // "不重试"从依赖消息串的偶然变成契约(批次 7 附录 B 发现 4)。
        if (hasOversizedBodyMarker(error)) {
            return -1;
        }

        // --- 结构化路径:HttpStatusException ---
        if (error instanceof HttpStatusException hse) {
            return shouldRetryHttp(hse, attempt);
        }

        // --- SSE 流内错误帧路径(round 400):过载/限流/服务端错误 → 退避重试 ---
        if (error instanceof SseStreamException sse) {
            // SSE 帧没有响应头,取不到 Retry-After,只能指数退避
            return sse.retryable() ? computeDelay(attempt) : -1;
        }

        // --- 流未正常结束(round 491,审查 §2.13):截断 / 网关返回非 SSE 响应 ---
        // 与 SseStreamException 平级但语义不同:那是"流里推了 error 帧",这是"流根本没正常收尾"。
        // 两者都该退避重试,且都不该走网络文案匹配(消息串按设计就不含 timed out/EPIPE)。
        if (error instanceof StreamIncompleteException) {
            return computeDelay(attempt);
        }

        // --- 兜底路径:纯 IOException(网络层:超时/连接重置) ---
        return shouldRetryNetwork(error, attempt);
    }

    /**
     * 结构化判定(notes/32 D1~D6):
     * - 429/529 → 必重试(Retry-After 优先,否则指数退避)
     * - 500/502/503/504 → 重试(最多 2 次,比限流更保守)
     * - 408 Request Timeout → 重试(同 payload)
     * - 401/403/422/其他 4xx → 不重试(客户端错误)
     */
    /**
     * 沿 cause 链查找响应体超限标记。
     *
     * <p>{@code HttpClient.send} 会把 BodyHandler 抛出的 {@code UncheckedIOException}
     * 解包成顶层 {@code IOException},marker 因此常被埋在 cause 链里;只看顶层类型会漏判。
     * 深度上限防止异常链意外成环时死循环(异常对象可被人为自引用)。
     */
    private static boolean hasOversizedBodyMarker(Throwable error) {
        Throwable current = error;
        for (int depth = 0; current != null && depth < 16; depth++, current = current.getCause()) {
            if (current instanceof ResponseBodyTooLargeException) {
                return true;
            }
        }
        return false;
    }

    private static long shouldRetryHttp(HttpStatusException hse, int attempt) {
        int status = hse.statusCode();
        String retryAfter = hse.header("retry-after");
        long retryAfterMs = parseRetryAfter(retryAfter);

        // 速率限制/过载(429/529) → 重试
        if (status == 429 || status == 529) {
            return retryAfterMs >= 0 ? retryAfterMs : computeDelay(attempt);
        }
        // 服务端/网关错误(500/502/503/504) → 最多 2 次重试(保守)
        if (status == 500 || status == 502 || status == 503 || status == 504) {
            if (attempt >= 2) {
                return -1;
            }
            return retryAfterMs >= 0 ? retryAfterMs : computeDelay(attempt);
        }
        // 请求超时(408) → 重试
        if (status == 408) {
            return retryAfterMs >= 0 ? retryAfterMs : computeDelay(attempt);
        }
        // 其他(400/401/403/422) → 不重试
        return -1;
    }

    /**
     * 网络层兜底:超时/连接类异常 → 重试。
     * R454(G81):判定改按异常类型驱动——{@link java.net.SocketTimeoutException}/
     * {@link java.net.ConnectException}/{@link java.net.SocketException} 是确定性的
     * 网络层可重试信号;此前纯靠 {@code getMessage()} 文案匹配,Windows/JDK 与本地化
     * Locale 的报错文案(如 "Connection timed out: no further information"、中文 JDK)
     * 都可能不命中,导致该重试的网络抖动直接失败。文案匹配降为未知 IOException 的兜底。
     */
    static long shouldRetryNetwork(IOException error, int attempt) {
        if (error instanceof java.net.SocketTimeoutException
                || error instanceof java.net.ConnectException
                || error instanceof java.net.SocketException) {
            return computeDelay(attempt);
        }
        String msg = error.getMessage() == null ? "" : error.getMessage();
        if (msg.contains("timed out") || msg.contains("Connection reset")
                || msg.contains("connection error") || msg.contains("EPIPE")) {
            return computeDelay(attempt);
        }
        return -1;
    }

    /**
     * 解析 Retry-After 响应头(notes/32 D6)。按 RFC 7231,该头只有两种合法形态:
     * <ul>
     *   <li>非负整数秒(如 {@code "3"} → 3000ms)。刻意不做"毫秒语义"猜测 ——
     *       旧实现 {@code numeric<=86400 视为秒、否则视为毫秒} 的启发式,实测会把
     *       毫秒语义的 {@code 30000}(30s)解析成 30,000,000ms(8.3 小时);
     *       与其猜,不如按标准按秒解析、再由指数退避兜底;</li>
     *   <li>HTTP-date(RFC 1123,如 {@code Wed, 09 Sep 2026 12:00:00 GMT}):
     *       按与当前时间的差值计算(见 {@link DateTimeFormatter#RFC_1123_DATE_TIME});</li>
     * </ul>
     * 无效/缺失/负数/已过期的日期返回 -1(调用方用指数退避兜底);
     * 任何有效结果都会夹断到 {@link #MAX_DELAY_MS},防止异常大的头值导致超长休眠。
     */
    static long parseRetryAfter(String value) {
        if (value == null || value.isBlank()) {
            return -1;
        }
        String v = value.strip();
        try {
            long seconds = Long.parseLong(v);
            if (seconds < 0) {
                return -1; // RFC 7231 要求非负整数
            }
            return Math.min(seconds * 1000, MAX_DELAY_MS);
        } catch (NumberFormatException ignored) {
            // 不是纯数字,按 HTTP-date 解析
        }
        try {
            ZonedDateTime date = ZonedDateTime.parse(v, DateTimeFormatter.RFC_1123_DATE_TIME);
            long diffMs = Duration.between(ZonedDateTime.now(date.getZone()), date).toMillis();
            if (diffMs <= 0) {
                return -1; // 已过期 → 立即可重试,交给调用方兜底
            }
            return Math.min(diffMs, MAX_DELAY_MS);
        } catch (DateTimeParseException ignored) {
            return -1;
        }
    }

    /** 退避延迟:基准值按 2 的幂增长并夹到上限,再叠加 ±25% 抖动。 */
    private static long computeDelay(int attempt) {
        long delay = BASE_DELAY_MS * (1L << Math.min(attempt, 10));
        delay = Math.min(delay, MAX_DELAY_MS);
        long jitter = (long) (delay * 0.25 * (RNG.nextDouble() * 2 - 1));
        return Math.max(0, delay + jitter);
    }

    /** 休眠指定的退避时长(薄封装)。 */
    public static void sleep(long ms) throws InterruptedException {
        Thread.sleep(ms);
    }
}
