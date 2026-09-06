package dev.jclaudecode.llm;

import java.io.IOException;

/**
 * Agent loop 与模型供应商之间的唯一接口(ADR-002)。
 * 各家协议差异(Anthropic SSE / OpenAI chat completions / 工具调用格式)都由实现类抹平。
 */
public interface ChatProvider {

    ProviderInfo info();

    /**
     * 执行一次流式调用,返回本轮 assistant 内容块与停因。
     * 网络/协议错误以 IOException 抛出,由 loop 统一转可读错误(NFR-4)。
     */
    AssistantTurn stream(TurnRequest request, Listener listener) throws IOException, InterruptedException;

    /** 流式进度回调(给 TUI 实时显示文本增量)。 */
    @FunctionalInterface
    interface Listener {
        void onTextDelta(String text);

        default void onTurnFinished(AssistantTurn turn) {
        }
    }
}
