package dev.jclaudecode.loop;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * 工具执行观察者(FR-30:让 CLI 显示"正在执行工具…"),headless 模式可借此输出结构化工具事件。
 *
 * <p><b>并发契约(重要)</b>:{@code AgentLoop} 会把只读工具批量提交到虚拟线程池并发执行,
 * 因此 {@link #onToolStart} / {@link #onToolEnd} <b>可能同时从多个虚拟线程回调</b>,
 * 且同一批内 onToolEnd 的到达顺序不保证与提交顺序一致。实现方需自行保证线程安全
 * (内部加锁或用并发容器),不要在回调里做"必须串行"的终端绘制而不加锁。
 * 相比之下 {@link #onCompaction} 只在主线程触发。
 *
 * <p>回调失败会直接打断工具执行,故实现应尽量轻量、不抛异常。
 */
public interface ToolObserver {

    /**
     * 工具开始执行前回调。
     *
     * @param toolName 工具名
     * @param input    模型给出的原始入参(JsonNode,可能为缺失节点);只读,勿修改
     */
    void onToolStart(String toolName, JsonNode input);

    /**
     * 带 tool_use id 的开始回调(审查批次 10 严重 2 新增)。
     *
     * <p>为什么需要:{@link #onToolStart} 拿不到 id,而 {@code AgentLoop} 会把只读工具
     * <b>并发</b>执行 —— 同一批里两个同名工具的 {@code onToolEnd} 到达顺序不保证与提交
     * 顺序一致。只按工具名配对时,两条调用会互相领走对方的 input,导致事件流里
     * {@code tool_use.id} 与 {@code input} 张冠李戴(见 {@code HeadlessOutput})。
     *
     * <p>做成 default 并转调 {@link #onToolStart},已有实现方零改动;需要精确配对的
     * 实现方(如无头事件流)覆写本方法即可。合成 {@code toolUseId} 可能为 null
     * (非真实工具调用的合成事件),实现方需容忍。
     *
     * @param toolName  工具名
     * @param toolUseId 配对的 tool_use id;合成事件可能为 null
     * @param input     模型给出的原始入参 JsonNode
     */
    default void onToolStartWithId(String toolName, String toolUseId, JsonNode input) {
        onToolStart(toolName, input);
    }

    /**
     * 工具执行结束后回调(成功、失败、被拒、被中断都会回调)。
     *
     * @param toolName       工具名
     * @param toolUseId      配对的 tool_use id,可用于把事件与具体调用关联起来
     * @param success        true = 正常返回;false = 报错/被拒/被中断
     * @param resultPreview  结果摘要:成功时为内容预览(约 80 字符,换行已折叠),失败时为原因
     */
    void onToolEnd(String toolName, String toolUseId, boolean success, String resultPreview);

    /**
     * 带耗时的结束回调(notes/190 D1,round 248):真实执行过 invoke 的路径在 {@link #onToolEnd}
     * 之后补调本方法;preflight 拒绝(未注册/deny/用户拒绝)不调(非执行耗时)。
     * default 空实现保证已有观察者零改动。
     *
     * @param durationText 已格式化的耗时文本(如 "35ms"、"1.2s"),由 {@code AgentLoop.formatDuration} 现算
     */
    default void onToolEndDuration(String toolName, String toolUseId, boolean success,
                                   String resultPreview, String durationText) {
    }

    /**
     * 上下文压缩发生后的回调(FR-07b)。
     *
     * <p>默认空实现,已有观察者无需改动即可编译通过。压缩只在主线程进行,故该回调不存在并发问题。
     *
     * @param summaryPreview    本次生成的摘要预览(约 80 字符)
     * @param preservedMessages 压缩后原样保留的最近消息条数
     */
    default void onCompaction(String summaryPreview, int preservedMessages) {
    }

    /**
     * 空实现:所有回调什么都不做。用于 headless 场景或构造器默认值,
     * 避免调用方到处写 null 判断。
     *
     * @return 无副作用的观察者实例
     */
    static ToolObserver noop() {
        return new ToolObserver() {
            @Override
            public void onToolStart(String toolName, JsonNode input) {
            }

            @Override
            public void onToolEnd(String toolName, String toolUseId, boolean success, String resultPreview) {
            }
        };
    }
}
