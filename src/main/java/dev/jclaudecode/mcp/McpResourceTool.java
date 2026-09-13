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
 * 把 server 的 resources 包装成一个名为 <b>{@code <server>_read_resource}</b> 的工具,
 * 模型按需调用并传入 uri 读取资源内容。
 *
 * <p>注意工具名<b>没有</b> {@code mcp_} 前缀——实际生成的是 {@code <server>_read_resource}
 * (见构造方法里的 {@code client.serverName() + "_read_resource"}),
 * 与 {@code McpTool} 的 {@code <server>_<tool>} 命名保持一致;早期文档里写的
 * {@code mcp_<server>_read_resource} 与实现不符,以实现为准。
 *
 * <p>设计取舍:
 * <ul>
 *   <li>一个 server 只注册<b>一个</b>读资源的工具(而不是每个资源一个工具):
 *       资源数量可变、URI 通常是参数化的,逐资源注册会让工具表爆炸且不稳定。</li>
 *   <li>description 附可用资源与模板清单(模型据此选 uri),并允许自定义 URI:
 *       资源清单只是快照,server 往往还支持清单外的 URI。</li>
 *   <li>权限:readOnly=false → 默认 ASK(读 server 侧数据,内容不可知,notes/21 §4)。</li>
 *   <li>只消费 text 块,二进制由 {@code McpClient.readResource} 内部跳过并标注。</li>
 * </ul>
 */
public final class McpResourceTool implements Tool {

    private final McpClient client;
    private final ToolSpec spec;

    /**
     * 构造适配器:按 server 当前暴露的资源/模板生成 description 与参数 schema。
     *
     * <p>description 在构造期一次性生成,之后不再刷新——如果 server 的资源清单
     * 在运行中变化,需要重建本适配器才能反映。
     *
     * @param client 已握手且声明了 resources 能力的 MCP 客户端
     */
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
                McpTool.registeredToolName(client.serverName(), "read_resource"),
                desc.toString(),
                parameters,
                false, false); // readOnly=false → ASK
    }

    /** 本工具所属的 MCP server 原始名({@code /doctor} 按 server 去重计数用)。 */
    public String mcpServerName() {
        return client.serverName();
    }

    /**
     * 工具规格:名称 {@code <server>_read_resource}、必填 uri 参数、readOnly=false。
     *
     * @return 构造期固定的工具规格
     */
    @Override
    public ToolSpec spec() {
        return spec;
    }

    /**
     * 按 uri 读取 server 侧资源内容。
     *
     * @param ctx 工具执行上下文(本适配器不使用,状态由 MCP 客户端承载)
     * @param input 形如 {@code {"uri":"..."}} 的入参
     * @return 资源文本内容(非文本块会被跳过并在结果末尾标注)
     * @throws ToolException uri 缺失,或 server 侧返回协议错误(uri 不存在等)
     * @throws IOException 传输故障
     */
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
