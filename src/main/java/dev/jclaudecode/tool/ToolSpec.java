package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;

/**
 * 工具契约(发给模型的那一半,Provider 中立):name / description / parameters(JSON Schema)。
 * 能力标记 readOnly / destructive 是契约的一部分 —— 权限门与未来并行调度都读它(ADR-003)。
 *
 * 设计取舍:
 * - 紧凑构造里把 null / 非对象的 parameters 归一成空对象节点:无参工具(如 RepoMap)
 *   传空对象比传 null 安全,下游序列化与 Provider 校验都不会因此炸掉;
 * - readOnly 与 destructive 正交:destructive 描述"可能造成不可逆损失"
 *   (如 Write 覆盖文件),并不蕴含"非只读";权限门主要看 readOnly,
 *    destructive 留给交互层的提示文案与未来的并行调度;
 * - description 是模型挑选工具的唯一依据,应写清"什么时候该用它"而不是复述参数。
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

    /**
     * 构造非破坏性(destructive=false)的工具契约。
     *
     * @param name        工具名,需在 {@link ToolRegistry} 内唯一
     * @param description 给模型看的用途说明
     * @param parameters  JSON Schema 对象;null 会被归一成空对象
     * @param readOnly    是否只读(只读且路径在 cwd 内的工具会被权限门自动放行)
     * @return 工具契约
     */
    public static ToolSpec of(String name, String description, JsonNode parameters, boolean readOnly) {
        return new ToolSpec(name, description, parameters, readOnly, false);
    }
}
