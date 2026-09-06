package dev.jclaudecode.llm;

import java.io.IOException;
import java.util.Random;

/**
 * API 重试工具(notes/08/09 学习:429 限流 / 529 过载 / 网络超时)。
 * 指数退避:delay = BASE * 2^attempt + jitter,上限 MAX_DELAY。
 * v0.1 不主动调用;v0.2 由 Provider 在 catch 中调用。
 */
public final class WithRetry {

    public static final long BASE_DELAY_MS = 1000;
    public static final long MAX_DELAY_MS = 30_000;
    public static final int MAX_ATTEMPTS = 3;

    private static final Random RNG = new Random();

    private WithRetry() {
    }

    /**
     * 判断是否可重试 + 计算延迟。
     *
     * @return 可重试则返回延迟 ms;不可重试返回 -1
     */
    public static long shouldRetry(IOException error, int attempt) {
        if (attempt >= MAX_ATTEMPTS) {
            return -1;
        }
        String msg = error.getMessage() == null ? "" : error.getMessage();
        // 429 速率限制
        if (msg.contains("429") || msg.contains("rate_limit") || msg.contains("Server is busy")) {
            return computeDelay(attempt);
        }
        // 529 过载
        if (msg.contains("529") || msg.contains("overloaded")) {
            return computeDelay(attempt);
        }
        // 网络超时 / 连接重置
        if (msg.contains("timed out") || msg.contains("Connection reset")
                || msg.contains("connection error") || msg.contains("EPIPE")) {
            return computeDelay(attempt);
        }
        return -1;
    }

    private static long computeDelay(int attempt) {
        long delay = BASE_DELAY_MS * (1L << attempt);
        delay = Math.min(delay, MAX_DELAY_MS);
        // 加 jitter:±25%
        long jitter = (long) (delay * 0.25 * (RNG.nextDouble() * 2 - 1));
        return Math.max(0, delay + jitter);
    }

    public static void sleep(long ms) throws InterruptedException {
        Thread.sleep(ms);
    }
}
