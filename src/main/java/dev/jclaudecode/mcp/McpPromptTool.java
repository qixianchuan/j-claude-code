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
 * 把 server 的 prompts 包装成一个名为 <b>{@code <server>_get_prompt}</b> 的工具,
 * 模型按需取模板渲染结果。
 *
 * <p>注意工具名<b>没有</b> {@code mcp_} 前缀——实际生成的是 {@code <server>_get_prompt}
 * (见构造方法里的 {@code client.serverName() + "_get_prompt"}),
 * 与 {@code McpTool} 的 {@code <server>_<tool>} 命名保持一致;早期文档里写的
 * {@code mcp_<server>_get_prompt} 与实现不符,以实现为准。
 *
 * <p>设计取舍:
 * <ul>
 *   <li>一个 server 只注册<b>一个</b>取模板的工具,模板名通过 {@code name} 参数传入:
 *       prompt 清单会变,逐模板注册会让工具表随 server 变动而抖动。</li>
 *   <li>description 附可用提示词清单(模型据此选 name)。</li>
 *   <li>权限:模板是 server 公开内容 → readOnly=true(自动放行,notes/21 §4)。</li>
 *   <li>arguments 为可选对象,原样透传给 server 渲染,本地不校验(权威校验在 server 侧)。</li>
 * </ul>
 */
public final class McpPromptTool implements Tool {

    private final McpClient client;
    private final ToolSpec spec;

    /**
     * 构造适配器:按 server 当前暴露的提示词清单生成 description 与参数 schema。
     *
     * <p>清单为空时 description 会写明"(server 未暴露任何提示词)",
     * 让模型知道该工具此刻不可用,而不是盲目猜一个 name。
     *
     * @param client 已握手且声明了 prompts 能力的 MCP 客户端
     */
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
                McpTool.registeredToolName(client.serverName(), "get_prompt"),
                desc.toString(),
                parameters,
                true, false); // 读模板内容 → 只读,自动放行
    }

    /** 本工具所属的 MCP server 原始名({@code /doctor} 按 server 去重计数用)。 */
    public String mcpServerName() {
        return client.serverName();
    }

    /**
     * 工具规格:名称 {@code <server>_get_prompt}、必填 name + 可选 arguments、readOnly=true。
     *
     * @return 构造期固定的工具规格
     */
    @Override
    public ToolSpec spec() {
        return spec;
    }

    /**
     * 取指定提示词模板的渲染结果。
     *
     * <p>arguments 非对象时按"无参数"处理而不是报错:模板参数本来就是可选的,
     * 模型经常会漏传或传成空值,严格要求会徒增失败率。
     *
     * @param ctx 工具执行上下文(本适配器不使用,状态由 MCP 客户端承载)
     * @param input 形如 {@code {"name":"...","arguments":{...}}} 的入参
     * @return 渲染后的文本;非文本消息块会被跳过并计数标注
     * @throws ToolException name 缺失,或 server 侧返回协议错误(name 不存在、缺必填参数等)
     * @throws IOException 传输故障
     */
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
