package dev.jclaudecode.session;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * 一次模型调用的用量记录（spike：workbuddy T1-23 借鉴 · 原始粒度先行）。
 *
 * <p><b>为什么要有它</b>：{@link dev.jclaudecode.llm.UsageTracker} 只把累计值放在内存里，
 * 且原始逐轮明细只保留最近 {@code RECENT_LIMIT} 条 —— 进程退出即丢、更早的轮次无法回看。
 * 一旦将来为了出报表而只在内存里聚合成一个总数，再想回答"哪一轮调用异常"就永远没有据可查。
 * 本记录把**逐调用原始粒度**落到会话转写上，聚合视图一律由它派生（见
 * {@link UsageLedger}）。</p>
 *
 * <p><b>为什么 {@code measured} 与估算要分列，而不是只留一个数</b>：供应商回了 usage 就是
 * 实测，没回就用 {@code TokenEstimator} 估 —— 两者混在一起会让"这钱到底花在哪"说不清。
 * 记录本身带来源标记，聚合时也分列，报表才可信。</p>
 *
 * <p><b>缓存字段的"未知"态</b>：与 {@link dev.jclaudecode.llm.Usage} 同一口径，
 * 供应商未回时为 {@code -1}（不是 0）。0 意味着"确认没有缓存用量"，{@code -1} 意味着
 * "这次不知道" —— 用 0 冒充未知会算出一个偏低的假数字。</p>
 *
 * @param measured            来源：{@code true} = 供应商实测；{@code false} = 本地估算
 * @param inputTokens         输入 token（提示侧，不含缓存命中/写入）；未知时 -1
 * @param outputTokens        输出 token（生成侧）；未知时 -1
 * @param cacheReadTokens     缓存命中的输入 token（0.1× 计费）；供应商未回时 -1
 * @param cacheCreationTokens 写入缓存的输入 token（1.25× 计费）；供应商未回时 -1
 * @param providerId          供应商标识（如 {@code anthropic}）；未知时 null
 * @param modelId             模型标识；未知时 null
 * @param epochMillis         记录时刻（Unix 毫秒），用于按日聚合
 */
public record UsageRecord(boolean measured, long inputTokens, long outputTokens,
                          long cacheReadTokens, long cacheCreationTokens,
                          String providerId, String modelId, long epochMillis) {

    /** 来源标记：实测。 */
    public static final String SOURCE_MEASURED = "measured";
    /** 来源标记：估算。 */
    public static final String SOURCE_ESTIMATED = "estimated";

    /**
     * 来源标记（写进 JSONL 的 {@code source} 字段）。
     *
     * @return {@link #SOURCE_MEASURED} 或 {@link #SOURCE_ESTIMATED}
     */
    public String source() {
        return measured ? SOURCE_MEASURED : SOURCE_ESTIMATED;
    }

    /**
     * 从 JSONL 的一行（已解析）还原记录。
     *
     * <p>字段缺失一律按"未知"处理（{@code -1} / null），不抛异常 ——
     * 转写文件可能来自更早的版本，解析失败不该让整个会话不可用。
     *
     * @param node 已解析的 JSON 节点（{@code type} 必须为 {@code usage}）
     * @return 还原出的记录
     */
    static UsageRecord fromJson(JsonNode node) {
        boolean measured = SOURCE_MEASURED.equals(node.path("source").asText(""));
        String provider = node.path("provider").isTextual() ? node.path("provider").asText() : null;
        String model = node.path("model").isTextual() ? node.path("model").asText() : null;
        return new UsageRecord(measured,
                node.path("input").asLong(-1),
                node.path("output").asLong(-1),
                node.path("cacheRead").asLong(-1),
                node.path("cacheCreation").asLong(-1),
                provider, model,
                node.path("ts").asLong(0));
    }
}
