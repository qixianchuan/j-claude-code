package dev.jclaudecode.llm;

/**
 * 一次模型调用的用量(notes/337,学自 soloncode-ref 的 {@code RunEndEvent.metrics} 与
 * {@code estimateCostUsd};缓存字段 notes/364,阶段十 G53)。
 *
 * <p><b>为什么带"未知"态</b>:不是所有供应商/流式协议都会回用量(OpenAI 需要
 * {@code stream_options.include_usage},部分自建网关不认这个参数)。与其用 0 冒充"没消耗",
 * 不如用 {@link #UNKNOWN} 明确表达"这次不知道",否则预算熔断会算出一个偏低的假数字。</p>
 *
 * <p><b>缓存字段(notes/364)</b>:Anthropic 的缓存 token 与 {@code input_tokens}
 * <u>互不包含</u>——命中 1M 的请求,input_tokens 不含这 1M。成本因此必须分档算:
 * 命中 0.1×、写入 1.25×(见 {@link UsageTracker})。OpenAI 侧缓存是服务端自动的,
 * 不回这两个字段,恒为 {@code -1}(未知)。</p>
 *
 * @param inputTokens         输入 token(提示侧,不含缓存命中/写入);未知时 -1
 * @param outputTokens        输出 token(生成侧);未知时 -1
 * @param cacheReadTokens     缓存命中的输入 token(0.1× 计费);供应商未回时 -1
 * @param cacheCreationTokens 写入缓存的输入 token(1.25× 计费);供应商未回时 -1
 */
public record Usage(int inputTokens, int outputTokens, int cacheReadTokens, int cacheCreationTokens) {

    /** 未知用量:供应商未回。 */
    public static final Usage UNKNOWN = new Usage(-1, -1);

    /**
     * 两参兼容构造器(notes/337 既有调用方与测试零改动):缓存字段按"未知"处理。
     *
     * @param inputTokens  输入 token
     * @param outputTokens 输出 token
     */
    public Usage(int inputTokens, int outputTokens) {
        this(inputTokens, outputTokens, -1, -1);
    }

    /** 两侧都拿到了才叫已知(缓存字段不参与判定——OpenAI 永远不回它们)。 */
    public boolean isKnown() {
        return inputTokens >= 0 && outputTokens >= 0;
    }

    /** 供应商是否回报了缓存信息(任一字段 >= 0 即是)。 */
    public boolean hasCacheInfo() {
        return cacheReadTokens >= 0 || cacheCreationTokens >= 0;
    }

    /** 总 token(输入+输出);未知时返回 -1。缓存 token 不计入——它是输入的另一种计费形态。 */
    public int total() {
        return isKnown() ? inputTokens + outputTokens : -1;
    }

    /**
     * 相加(用于累计);任一侧未知则结果未知——宁可显示"未知",也不把缺失当 0。
     * 缓存字段逐项求和,任一侧未知则该字段整体未知。
     */
    public Usage plus(Usage other) {
        if (other == null) {
            return this;
        }
        if (!isKnown() || !other.isKnown()) {
            return UNKNOWN;
        }
        return new Usage(inputTokens + other.inputTokens(), outputTokens + other.outputTokens(),
                sumOrUnknown(cacheReadTokens, other.cacheReadTokens),
                sumOrUnknown(cacheCreationTokens, other.cacheCreationTokens));
    }

    private static int sumOrUnknown(int a, int b) {
        return a < 0 || b < 0 ? -1 : a + b;
    }
}
