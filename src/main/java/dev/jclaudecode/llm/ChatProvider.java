package dev.jclaudecode.llm;

import java.io.IOException;

/**
 * Agent loop 与模型供应商之间的唯一接口(ADR-002)。
 * 各家协议差异(Anthropic SSE / OpenAI chat completions / 工具调用格式)都由实现类抹平。
 */
public interface ChatProvider {

    /**
     * 供应商的身份信息,用于日志、UI 展示与 session_meta 落盘(notes/14 D3)。
     *
     * @return 非 null 的标识信息,至少包含 id / displayName / model
     */
    ProviderInfo info();

    /**
     * 执行一次流式调用,返回本轮 assistant 内容块与停因。
     * 网络/协议错误以 IOException 抛出,由 loop 统一转可读错误(NFR-4)。
     *
     * @param request  系统提示 + 消息历史 + 工具定义 + 输出上限;实现方不得修改传入列表
     * @param listener 流式回调(可为 null,表示不关心增量)
     * @return 本轮结果;不会为 null
     * @throws IOException          网络错误、非 2xx 响应或协议解析失败
     * @throws InterruptedException 调用被中断;实现方应保留中断标记
     */
    AssistantTurn stream(TurnRequest request, Listener listener) throws IOException, InterruptedException;

    /**
     * 流式进度回调(给 TUI 实时显示文本增量)。
     *
     * <p>回调直接来自读流线程,实现方若要把增量交给 UI 线程需自行做线程切换;
     * 回调内抛出的异常会中断整个流,故应保持轻量。
     */
    @FunctionalInterface
    interface Listener {
        /**
         * 收到一段文本增量(可能只是一个字符的一部分,不要假定按行或按词切分)。
         *
         * @param text 增量文本,不含思考块与工具入参
         */
        void onTextDelta(String text);

        /**
         * 整轮流读完、内容块定稿后回调一次(默认空实现)。
         * 适合在此输出换行、落盘或统计用量 —— 此时 {@link AssistantTurn} 已完整。
         *
         * @param turn 本轮完整结果(内容块 + 停因)
         */
        default void onTurnFinished(AssistantTurn turn) {
        }

        /**
         * R456(G84):取消轮询点。provider 的 SSE 读循环每收到一帧后检查一次,
         * 返回 true 时停止读取并抛 CancellationException——流式请求是长时间阻塞操作,
         * 而 java HttpClient 的响应体不响应线程中断,取消只能靠协作式轮询。
         * 默认 false(不取消),既有实现零改动。
         */
        default boolean isCancelled() {
            return false;
        }

        /**
         * R466:输出 token 用量增量回调(SSE usage 帧到达时触发,一轮可能多次)。
         * 用于 UI 实时显示"输出中已消耗多少 token";默认空实现,不关心零改动。
         * 目前仅 Anthropic 方言提供(message_delta 携带增量 usage);OpenAI 兼容流
         * 的 usage 需要 stream_options 且多数端点不回,暂不提供。
         */
        default void onOutputUsage(int outputTokens) {
        }
    }
}
