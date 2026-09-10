package dev.jclaudecode.llm;

/**
 * 一次模型调用的用量(notes/337,学自 soloncode-ref 的 {@code RunEndEvent.metrics} 与
 * {@code estimateCostUsd})。
 *
 * <p><b>为什么带"未知"态</b>:不是所有供应商/流式协议都会回用量(OpenAI 需要
 * {@code stream_options.include_usage},部分自建网关不认这个参数)。与其用 0 冒充"没消耗",
 * 不如用 {@link #UNKNOWN} 明确表达"这次不知道",否则预算熔断会算出一个偏低的假数字。</p>
 *
 * @param inputTokens  输入 token(提示侧);未知时 -1
 * @param outputTokens 输出 token(生成侧);未知时 -1
 */
public record Usage(int inputTokens, int outputTokens) {

    /** 未知用量:供应商未回。 */
    public static final Usage UNKNOWN = new Usage(-1, -1);

    /** 两侧都拿到了才叫已知。 */
    public boolean isKnown() {
        return inputTokens >= 0 && outputTokens >= 0;
    }

    /** 总 token;未知时返回 -1。 */
    public int total() {
        return isKnown() ? inputTokens + outputTokens : -1;
    }

    /** 相加(用于累计);任一侧未知则结果未知——宁可显示"未知",也不把缺失当 0。 */
    public Usage plus(Usage other) {
        if (other == null) {
            return this;
        }
        if (!isKnown() || !other.isKnown()) {
            return UNKNOWN;
        }
        return new Usage(inputTokens + other.inputTokens(), outputTokens + other.outputTokens());
    }
}
