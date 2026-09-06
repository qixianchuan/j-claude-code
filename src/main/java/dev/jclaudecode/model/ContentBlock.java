package dev.jclaudecode.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * 消息内容块,对应 Anthropic Messages API 中 content 数组的成员。
 * 覆盖四类:文本、思考、工具调用请求、工具结果。
 *
 * 学习依据:docs/notes/01 —— SDK 消息生命周期里 assistant 的 content blocks
 * (text / tool_use)与 user 侧喂回的 tool_result,是 agent loop 的最小数据单元。
 */
public sealed interface ContentBlock
        permits ContentBlock.Text,
                ContentBlock.Thinking,
                ContentBlock.ToolUse,
                ContentBlock.ToolResult {

    /** 转成 Anthropic Messages API 的消息内容块 JSON 表示。 */
    JsonNode toJsonNode();

    /** 纯文本块。 */
    record Text(String text) implements ContentBlock {
        @Override
        public JsonNode toJsonNode() {
            return JsonNodeFactory.instance.objectNode().put("type", "text").put("text", text);
        }
    }

    /** 思考块(仅扩展思考场景,骨架期预留)。 */
    record Thinking(String thinking) implements ContentBlock {
        @Override
        public JsonNode toJsonNode() {
            return JsonNodeFactory.instance.objectNode().put("type", "thinking").put("thinking", thinking);
        }
    }

    /**
     * 工具调用请求块(assistant 侧输出):由模型发出,id 用于回填 tool_result。
     */
    record ToolUse(String id, String name, JsonNode input) implements ContentBlock {

        public static ToolUse withInput(String id, String name, JsonNode input) {
            JsonNode effective = input == null || input.isNull()
                    ? JsonNodeFactory.instance.objectNode()
                    : input;
            return new ToolUse(id, name, effective);
        }

        @Override
        public JsonNode toJsonNode() {
            ObjectNode node = JsonNodeFactory.instance.objectNode();
            node.put("type", "tool_use");
            node.put("id", id);
            node.put("name", name);
            node.set("input", input);
            return node;
        }
    }

    /**
     * 工具结果块(user 侧喂回):必须携带对应的 tool_use id。
     * 失败时 isError=true,模型会看到拒绝/错误消息并调整策略。
     */
    record ToolResult(String toolUseId, String content, boolean isError) implements ContentBlock {

        public static ToolResult ok(String toolUseId, String content) {
            return new ToolResult(toolUseId, content, false);
        }

        public static ToolResult error(String toolUseId, String content) {
            return new ToolResult(toolUseId, content, true);
        }

        @Override
        public JsonNode toJsonNode() {
            ObjectNode node = JsonNodeFactory.instance.objectNode();
            node.put("type", "tool_result");
            node.put("tool_use_id", toolUseId);
            node.put("content", content);
            if (isError) {
                node.put("is_error", true);
            }
            return node;
        }
    }
}
