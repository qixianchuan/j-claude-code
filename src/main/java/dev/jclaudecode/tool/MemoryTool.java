package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.file.Path;

/**
 * 长期记忆工具(notes/326,学自 soloncode-ref MemoryProvider 双作用域模型):
 * 模型可读取两个作用域的记忆全文,或追加新记忆条目。
 *
 * <p><b>契约</b>:action=read(默认,只读)/ append(写);scope=project(默认,当前项目)
 * / global(用户全局)。append 非只读 → 工具标 readOnly=false,由权限门常规裁决;
 * 项目域路径在 cwd 内,global 域在 ~/.jclaudecode(路径越界防护对内置工具不生效,
 * 该工具本身就是被授权的记忆读写入口)。</p>
 */
public final class MemoryTool implements Tool {

    private static final ObjectNode PARAMETERS = buildParameters();

    private static ObjectNode buildParameters() {
        ObjectNode action = JsonNodeFactory.instance.objectNode();
        action.put("type", "string");
        ArrayNode actionEnum = JsonNodeFactory.instance.arrayNode().add("read").add("append");
        action.set("enum", actionEnum);
        action.put("description", "read=读取记忆全文;append=追加一条记忆");
        ObjectNode scope = JsonNodeFactory.instance.objectNode();
        scope.put("type", "string");
        ArrayNode scopeEnum = JsonNodeFactory.instance.arrayNode().add("project").add("global");
        scope.set("enum", scopeEnum);
        scope.put("description", "project=当前项目(默认);global=用户全局(跨项目通用认知)");
        ObjectNode entry = JsonNodeFactory.instance.objectNode();
        entry.put("type", "string");
        entry.put("description", "append 时必填:要记住的一条事实/偏好,一行以内");
        ObjectNode props = JsonNodeFactory.instance.objectNode();
        props.set("action", action);
        props.set("scope", scope);
        props.set("entry", entry);
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        node.put("type", "object");
        node.set("properties", props);
        return node;
    }

    @Override
    public ToolSpec spec() {
        return new ToolSpec("memory",
                "读写长期记忆。用户表达持久偏好(如'以后都用中文回复')或项目沉淀事实"
                        + "(如'该仓库构建命令是 mvn test')时,用 append 记下;需要回忆此前约定时用 read。"
                        + "跨项目通用认知用 scope=global,项目相关用 scope=project。",
                PARAMETERS,
                false,  // append 写文件,交权限门裁决
                false);
    }

    @Override
    public ToolResult invoke(ToolContext ctx, JsonNode input) throws ToolException {
        String action = input != null && input.hasNonNull("action")
                ? input.get("action").asText().strip() : "read";
        String scope = input != null && input.hasNonNull("scope")
                ? input.get("scope").asText().strip() : "project";
        if (!"project".equals(scope) && !"global".equals(scope)) {
            throw new ToolException("scope 只支持 project / global,收到: " + scope);
        }
        Path file = MemoryStore.fileFor(scope, ctx.cwd());
        switch (action) {
            case "read" -> {
                String content = MemoryStore.read(file);
                return new ToolResult(content == null
                        ? "(记忆为空:" + scope + " 域还没有任何记忆)"
                        : content);
            }
            case "append" -> {
                if (input == null || !input.hasNonNull("entry")
                        || input.get("entry").asText().isBlank()) {
                    throw new ToolException("append 需要 entry 参数(要记住的内容,一行以内)。");
                }
                String entry = input.get("entry").asText().strip();
                if (entry.length() > 500) {
                    entry = entry.substring(0, 500);
                }
                try {
                    MemoryStore.append(file, entry);
                    return new ToolResult("已记入 " + scope + " 域记忆: " + entry);
                } catch (java.io.IOException e) {
                    throw new ToolException("记忆写入失败: " + e.getMessage(), e);
                }
            }
            default -> throw new ToolException("action 只支持 read / append,收到: " + action);
        }
    }
}
