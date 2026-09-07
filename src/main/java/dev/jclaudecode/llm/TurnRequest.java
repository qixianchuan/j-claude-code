package dev.jclaudecode.llm;

import dev.jclaudecode.model.Message;
import dev.jclaudecode.tool.ToolSpec;

import java.util.List;

/**
 * Provider 适配器的统一入参(ADR-002):系统提示 + 中立消息 + 工具契约 + 输出上限。
 * loop 只依赖本结构与 ChatProvider,不感知各家协议。
 *
 * @param system    系统提示词;可为 null(例如压缩时的总结调用),此时 Anthropic 侧不发送该字段、
 *                  OpenAI 侧不生成 system 消息
 * @param messages  已规范化的消息历史(user/assistant 严格交替);不应为 null
 * @param tools     本轮开放给模型的工具契约;压总结调用时传空列表以禁止工具调用
 * @param maxTokens 本轮模型输出的 token 上限
 */
public record TurnRequest(
        String system,
        List<Message> messages,
        List<ToolSpec> tools,
        int maxTokens) {
}
