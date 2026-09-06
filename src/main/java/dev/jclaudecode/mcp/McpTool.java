package dev.jclaudecode.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import dev.jclaudecode.tool.Tool;
import dev.jclaudecode.tool.ToolContext;
import dev.jclaudecode.tool.ToolException;
import dev.jclaudecode.tool.ToolResult;
import dev.jclaudecode.tool.ToolSpec;

import java.io.IOException;

/**
 * MCP 工具适配器(notes/15 §4/§6):把服务端工具包装成 Tool。
 * - 工具名 = <server>_<tool>(防跨 server 冲突);
 * - parameters 透传 inputSchema;
 * - readOnly=false → 权限门默认 ASK(调用前用户同意,官方安全强制);
 * - 描述视为不可信,只原样透传。
 */
public final class McpTool implements Tool {

    private final McpClient client;
    private final String toolName;
    private final ToolSpec spec;

    public McpTool(McpClient client, McpClient.ToolSpec mcpTool) {
        this.client = client;
        this.toolName = mcpTool.name();
        this.spec = new ToolSpec(
                client.serverName() + "_" + toolName,
                mcpTool.description(),
                mcpTool.inputSchema(),
                false, false);
    }

    @Override
    public ToolSpec spec() {
        return spec;
    }

    @Override
    public ToolResult invoke(ToolContext ctx, JsonNode input) throws ToolException, IOException {
        try {
            return ToolResult.of(client.callTool(toolName, input));
        } catch (McpProtocolException e) {
            throw new ToolException(e.getMessage());
        }
    }
}