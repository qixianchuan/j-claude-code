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
 * MCP 提示词模板工具适配器(FR-54 / ADR-010):
 * 把 server 的 prompts 包装成 `mcp_<server>_get_prompt` 工具,模型按需取模板渲染结果。
 *
 * - description 附可用提示词清单(模型据此选 name);
 * - 权限:模板是 server 公开内容 → readOnly=true(自动放行,notes/21 §4);
 * - arguments 为可选对象,透传给 server 渲染。
 */
public final class McpPromptTool implements Tool {

    private final McpClient client;
    private final ToolSpec spec;

    public McpPromptTool(McpClient client) {
        this.client = client;
        StringBuilder desc = new StringBuilder(
                "获取 MCP server '" + client.serverName() + "' 的提示词模板渲染结果"
                        + "(返回结构化指令文本,可依此执行任务)。可用提示词:\n");
        var prompts = client.prompts();
        if (prompts.isEmpty()) {
            desc.append("(server 未暴露任何提示词)");
        }
        for (var p : prompts) {
            desc.append("- ").append(p.name())
                    .append(p.description().isBlank() ? "" : " — " + p.description()).append('\n');
        }

        ObjectNode properties = JsonNodeFactory.instance.objectNode();
        ObjectNode nameProp = properties.putObject("name");
        nameProp.put("type", "string");
        nameProp.put("description", "提示词名称(见上方清单)");
        properties.putObject("arguments").put("type", "object")
                .put("description", "可选参数,键值对传给模板");

        ObjectNode parameters = JsonNodeFactory.instance.objectNode();
        parameters.put("type", "object");
        parameters.set("properties", properties);
        parameters.putArray("required").add("name");

        this.spec = new ToolSpec(
                client.serverName() + "_get_prompt",
                desc.toString(),
                parameters,
                true, false); // 读模板内容 → 只读,自动放行
    }

    @Override
    public ToolSpec spec() {
        return spec;
    }

    @Override
    public ToolResult invoke(ToolContext ctx, JsonNode input) throws ToolException, IOException {
        String name = input.path("name").asText("");
        if (name.isBlank()) {
            throw new ToolException("参数 name 必填");
        }
        JsonNode arguments = input.path("arguments");
        if (!arguments.isObject()) {
            arguments = null;
        }
        try {
            return ToolResult.of(client.getPrompt(name, arguments));
        } catch (McpProtocolException e) {
            throw new ToolException(e.getMessage());
        }
    }
}
