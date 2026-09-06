package dev.jclaudecode.llm;

import dev.jclaudecode.model.ContentBlock;

import java.util.List;

/**
 * 一次模型调用(turn)的结果:本轮 assistant 的内容块 + 停因。
 * 停因为 "tool_use" 时,loop 应执行工具并继续;为 "end_turn" 时任务完成。
 */
public record AssistantTurn(List<ContentBlock> blocks, String stopReason) {

    public boolean wantsToolUse() {
        return "tool_use".equals(stopReason);
    }

    /** 本轮模型请求的工具调用(按出现顺序)。 */
    public List<ContentBlock.ToolUse> toolUses() {
        return blocks.stream()
                .filter(ContentBlock.ToolUse.class::isInstance)
                .map(ContentBlock.ToolUse.class::cast)
                .toList();
    }
}
