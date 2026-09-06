package dev.jclaudecode.llm;

import dev.jclaudecode.model.Message;
import dev.jclaudecode.tool.ToolSpec;

import java.util.List;

/**
 * Provider 适配器的统一入参(ADR-002):系统提示 + 中立消息 + 工具契约 + 输出上限。
 * loop 只依赖本结构与 ChatProvider,不感知各家协议。
 */
public record TurnRequest(
        String system,
        List<Message> messages,
        List<ToolSpec> tools,
        int maxTokens) {
}
