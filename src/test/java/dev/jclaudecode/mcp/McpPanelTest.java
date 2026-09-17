package dev.jclaudecode.mcp;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import dev.jclaudecode.cli.Cli;
import dev.jclaudecode.tool.ToolRegistry;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R514:/mcp 面板纯函数(Cli.handleMcpPanel)—— 按 server 归组注册表工具、
 * 连接句柄齐全时逐 server 摘要、TUI 无句柄时降级、未连接时给配置指路。
 * (放本包是为了直接复用 ScriptedTransport 构造真实 McpClient。)
 */
class McpPanelTest {

    private static McpClient connectedClient(ScriptedTransport transport) throws Exception {
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-03-26\","
                + "\"capabilities\":{\"tools\":{},\"resources\":{},\"prompts\":{}},"
                + "\"serverInfo\":{\"name\":\"srv\",\"version\":\"1.0\"}}}");
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":"
                + "{\"tools\":[{\"name\":\"search\",\"description\":\"搜索\"}]}}");
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{\"resources\":[]}}");
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":4,\"result\":{\"resourceTemplates\":[]}}");
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":5,\"result\":{\"prompts\":[]}}");
        return McpClient.connect(transport, "my-server");
    }

    @Test
    void panelGroupsRegistryToolsByServerAndShowsClientDetail() throws Exception {
        ScriptedTransport transport = new ScriptedTransport();
        McpClient client = connectedClient(transport);
        ToolRegistry registry = new ToolRegistry();
        registry.register(new McpTool(client, new McpClient.ToolSpec("search", "搜索",
                JsonNodeFactory.instance.objectNode())));
        if (client.hasResources()) {
            registry.register(new McpResourceTool(client));
        }

        String panel = Cli.handleMcpPanel(registry, List.of(client));

        assertTrue(panel.contains("已连接 1 个 server"), panel);
        assertTrue(panel.contains("[my-server] 已连接"), panel);
        assertTrue(panel.contains("工具 1"), "describe 应显示 client 侧清单规模(1 个工具): " + panel);
        assertTrue(panel.contains("my-server_search") && panel.contains("my-server_read_resource"),
                "注册工具名应逐个列出(含 resources 包装): " + panel);
        assertFalse(panel.contains("仅 REPL"), "有句柄就不该出现降级提示: " + panel);
    }

    @Test
    void panelDegradesGracefullyWithoutClientHandles() throws Exception {
        ScriptedTransport transport = new ScriptedTransport();
        McpClient client = connectedClient(transport);
        ToolRegistry registry = new ToolRegistry();
        registry.register(new McpTool(client, new McpClient.ToolSpec("search", "搜索",
                JsonNodeFactory.instance.objectNode())));

        String panel = Cli.handleMcpPanel(registry, null);

        assertTrue(panel.contains("已连接 1 个 server"), panel);
        assertTrue(panel.contains("仅 REPL"), "无句柄应出现降级提示: " + panel);
        assertTrue(panel.contains("my-server_search"), "注册表归组的工具名仍应展示: " + panel);
    }

    @Test
    void emptyRegistryGetsConfigGuidance() {
        String panel = Cli.handleMcpPanel(new ToolRegistry(), List.of());
        assertTrue(panel.contains("未连接任何 MCP server"), panel);
        assertTrue(panel.contains("/trust-mcp"), "应指路项目层授权: " + panel);
    }
}
