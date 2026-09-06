package dev.jclaudecode.loop;

import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;

import java.util.List;

/**
 * Token 估算工具(notes/09/10 学习):
 * 粗估消息列表的 token 数,4 字符 ≈ 1 token(经验法则)。
 * 用于 compaction 触发判断、token budget 监控。
 */
public final class TokenEstimator {

    /** 每 token 约 4 字符(英文经验法则;中文 1-2 token/字,此估算偏保守)。 */
    private static final double CHARS_PER_TOKEN = 4.0;

    private TokenEstimator() {
    }

    /** 估算消息列表的 token 数(序列化为 JSON 后按字符数)。 */
    public static int estimate(List<Message> messages) {
        long chars = 0;
        for (Message m : messages) {
            chars += m.toJsonNode().toString().length();
        }
        return (int) Math.ceil(chars / CHARS_PER_TOKEN);
    }

    /** 单条消息的 token 估算。 */
    public static int estimateMessage(Message message) {
        return (int) Math.ceil(message.toJsonNode().toString().length() / CHARS_PER_TOKEN);
    }

    /** Token 使用百分比(0.0~1.0)。 */
    public static double usageRatio(List<Message> messages, int contextLimit) {
        if (contextLimit <= 0) return 0;
        return Math.min(1.0, (double) estimate(messages) / contextLimit);
    }

    /** token 警告状态(notes/05b PDF ch19.1:60%/80%/100%)。 */
    public enum TokenStatus {
        OK,         // <60%
        WARNING,    // 60-80%
        CRITICAL,   // 80-100%
        OVER_LIMIT  // >100%
    }

    public static TokenStatus status(List<Message> messages, int contextLimit) {
        double ratio = usageRatio(messages, contextLimit);
        if (ratio > 1.0) return TokenStatus.OVER_LIMIT;
        if (ratio > 0.8) return TokenStatus.CRITICAL;
        if (ratio > 0.6) return TokenStatus.WARNING;
        return TokenStatus.OK;
    }

    /** 返回可读的状态文本。 */
    public static String statusText(List<Message> messages, int contextLimit) {
        int tokens = estimate(messages);
        double pct = usageRatio(messages, contextLimit) * 100;
        return String.format("[%s] ~%d tokens (%.0f%% of %d)",
                status(messages, contextLimit), tokens, pct, contextLimit);
    }
}
