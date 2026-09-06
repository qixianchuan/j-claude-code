package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;

/**
 * 工具契约(发给模型的那一半,Provider 中立):name / description / parameters(JSON Schema)。
 * 能力标记 readOnly / destructive 是契约的一部分 —— 权限门与未来并行调度都读它(ADR-003)。
 */
public record ToolSpec(
        String name,
        String description,
        JsonNode parameters,
        boolean readOnly,
        boolean destructive) {

    public ToolSpec {
        if (parameters == null || parameters.isNull() || !parameters.isObject()) {
            parameters = JsonNodeFactory.instance.objectNode();
        }
    }

    public static ToolSpec of(String name, String description, JsonNode parameters, boolean readOnly) {
        return new ToolSpec(name, description, parameters, readOnly, false);
    }
}
