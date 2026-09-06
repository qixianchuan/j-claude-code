package dev.jclaudecode.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.jclaudecode.tool.Tool;
import dev.jclaudecode.tool.ToolContext;
import dev.jclaudecode.tool.ToolException;
import dev.jclaudecode.tool.ToolResult;
import dev.jclaudecode.tool.ToolSpec;

import java.io.IOException;

/**
 * MCP 资源读取工具适配器(FR-54 / ADR-010):
 * 把 server 的 resources 包装成 `mcp_<server>_read_resource` 工具,模型按需调用
 * 传入 uri 读取资源内容。
 *
 * - description 附可用资源与模板清单(模型据此选 uri);
 * - 权限:readOnly=false → 默认 ASK(读 server 侧数据,内容不可知,notes/21 §4);
 * - 只消费 text 块,二进制由 McpClient.readResource 内部跳过并标注。
 */
public final class McpResourceTool implements Tool {

    private final McpClient client;
    private final ToolSpec spec;

    public McpResourceTool(McpClient client) {
        this.client = client;
        StringBuilder desc = new StringBuilder(
                "读取 MCP server '" + client.serverName() + "' 的上下文资源内容(数据库 schema/文档等)。"
                        + "URI 从以下可用资源中选择:\n");
        var resources = client.resources();
        var templates = client.resourceTemplates();
        if (resources.isEmpty() && templates.isEmpty()) {
            desc.append("(server 未暴露任何资源)");
        }
        for (var r : resources) {
            desc.append("- ").append(r.uri()).append(" — ").append(r.name())
                    .append(r.description().isBlank() ? "" : " (" + r.description() + ")").append('\n');
        }
        for (var t : templates) {
            desc.append("- ").append(t.uriTemplate()).append(" — ").append(t.name())
                    .append(t.description().isBlank() ? "" : " (" + t.description() + ")").append('\n');
        }
        desc.append("可自定义 server 支持的其他 URI。");

        ObjectNode properties = JsonNodeFactory.instance.objectNode();
        ObjectNode uriProp = properties.putObject("uri");
        uriProp.put("type", "string");
        uriProp.put("description", "要读取的资源 URI");

        ObjectNode parameters = JsonNodeFactory.instance.objectNode();
        parameters.put("type", "object");
        parameters.set("properties", properties);
        parameters.putArray("required").add("uri");

        this.spec = new ToolSpec(
                client.serverName() + "_read_resource",
                desc.toString(),
                parameters,
                false, false); // readOnly=false → ASK
    }

    @Override
    public ToolSpec spec() {
        return spec;
    }

    @Override
    public ToolResult invoke(ToolContext ctx, JsonNode input) throws ToolException, IOException {
        String uri = input.path("uri").asText("");
        if (uri.isBlank()) {
            throw new ToolException("参数 uri 必填");
        }
        try {
            return ToolResult.of(client.readResource(uri));
        } catch (McpProtocolException e) {
            throw new ToolException(e.getMessage());
        }
    }
}
