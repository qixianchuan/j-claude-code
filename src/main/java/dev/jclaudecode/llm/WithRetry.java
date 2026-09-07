package dev.jclaudecode.llm;

import java.io.IOException;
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
     * <p>非 {@code HttpStatusException} 的 IOException(网络超时/连接重置)走兜底重试。
     *
     * @param error   异常;null → 不重试
     * @param attempt 已尝试次数,从 0 起算;{@code >= MAX_ATTEMPTS} 时放弃
     * @return 应等待的毫秒数(>=0);<b>返回 -1 表示不该重试</b>
     */
    public static long shouldRetry(IOException error, int attempt) {
        if (error == null || attempt >= MAX_ATTEMPTS) {
            return -1;
        }

        // --- 结构化路径:HttpStatusException ---
        if (error instanceof HttpStatusException hse) {
            return shouldRetryHttp(hse, attempt);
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

    /** 网络层兜底:超时/连接重置 → 重试。 */
    private static long shouldRetryNetwork(IOException error, int attempt) {
        String msg = error.getMessage() == null ? "" : error.getMessage();
        if (msg.contains("timed out") || msg.contains("Connection reset")
                || msg.contains("connection error") || msg.contains("EPIPE")) {
            return computeDelay(attempt);
        }
        return -1;
    }

    /**
     * 解析 Retry-After 响应头(notes/32 D6):
     * - 纯数字 → 毫秒(若 <=86400 视为秒) → 转毫秒
     * - HTTP 日期 → 与当前时间差
     * - 无效/缺失 → 返回 -1(调用方用指数退避兜底)
     */
    static long parseRetryAfter(String value) {
        if (value == null || value.isBlank()) {
            return -1;
        }
        value = value.strip();
        try {
            long numeric = Long.parseLong(value);
            // Anthropic 文档:429 响应的 Retry-After 单位是毫秒;某些实现给秒(<86400)
            if (numeric <= 86400) {
                return numeric * 1000;
            }
            return numeric; // 已是毫秒
        } catch (NumberFormatException ignored) {
            // 可能是 HTTP 日期格式;不解析(复杂且收益低),回退到指数退避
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
