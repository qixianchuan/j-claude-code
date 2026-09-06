package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;

/**
 * 工具执行层(ADR-003):契约 ToolSpec 用于发给模型,schema 由实现声明式给出。
 * 执行结果统一为 ToolResult 文本(喂回模型的 tool_result);失败抛 ToolException,
 * 由执行器转 is_error 结果(FR-21)。
 */
public interface Tool {

    /** 工具契约:name/description/JSON Schema 参数/能力标记。 */
    ToolSpec spec();

    /**
     * 执行工具。
     *
     * @param ctx   ToolContext 工作目录、中断信号等
     * @param input 模型给出的工具参数(须符合 spec().parameters() 的 JSON Schema)
     */
    ToolResult invoke(ToolContext ctx, JsonNode input) throws ToolException, IOException, InterruptedException;
}
