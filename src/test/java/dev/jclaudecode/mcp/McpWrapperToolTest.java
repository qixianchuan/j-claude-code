package dev.jclaudecode.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.jclaudecode.tool.ToolContext;
import dev.jclaudecode.tool.ToolException;
import dev.jclaudecode.tool.ToolResult;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * MCP 包装工具 invoke 契约测试(notes/239 盲区 → notes/240 R303):
 * McpTool / McpResourceTool / McpPromptTool 的 spec 契约与 invoke 正常/错误分支。
 * client 层(McpClientTest)已覆盖协议解析;本类覆盖包装层:name 前缀、必填校验、
 * error 帧 → ToolException、arguments 非对象降级。
 */
class McpWrapperToolTest {

    /** 组装一个已完成握手的 McpClient:握手 5 行写进 transport.responses,后续响应由测试按 RPC 序追加。 */
    private static McpClient connectedClient(ScriptedTransport transport) throws IOException {
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-03-26\","
                + "\"capabilities\":{\"tools\":{},\"resources\":{},\"prompts\":{}},"
                + "\"serverInfo\":{\"name\":\"srv\",\"version\":\"1.0\"}}}");
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[]}}");
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{\"resources\":[]}}");
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":4,\"result\":{\"resourceTemplates\":[]}}");
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":5,\"result\":{\"prompts\":[]}}");
        return McpClient.connect(transport, "srv");
    }

    private static ToolContext ctx() {
        return new ToolContext(Path.of("."), new dev.jclaudecode.tool.FileStateCache());
    }

    // ---------- McpTool ----------

    @Test
    void mcpToolSpecPrefixesServerNameAndForcesAsk() throws IOException {
        McpClient client = connectedClient(new ScriptedTransport());
        ObjectNode schema = JsonNodeFactory.instance.objectNode();
        McpTool tool = new McpTool(client, new McpClient.ToolSpec("echo", "echo text", schema));
        assertEquals("srv_echo", tool.spec().name(), "工具名应为 <server>_<tool>");
        assertEquals("echo text", tool.spec().description());
        assertFalse(tool.spec().readOnly(), "MCP 工具副作用不可知 → 默认 ASK(notes/15 §4)");
    }

    @Test
    void mcpToolInvokePassesThroughAndWrapsProtocolError() throws Exception {
        // 正常:callTool 结果文本透传
        ScriptedTransport transport = new ScriptedTransport();
        McpClient client = connectedClient(transport);
        McpTool tool = new McpTool(client, new McpClient.ToolSpec("echo", "d",
                JsonNodeFactory.instance.objectNode()));
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":6,\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"pong\"}]}}");
        ToolResult ok = tool.invoke(ctx(), JsonNodeFactory.instance.objectNode());
        assertEquals("pong", ok.content());

        // 错误帧:McpProtocolException → ToolException(消息透出)
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":7,\"error\":{\"code\":-32000,\"message\":\"boom\"}}");
        ToolException e = assertThrows(ToolException.class,
                () -> tool.invoke(ctx(), JsonNodeFactory.instance.objectNode()));
        assertTrue(e.getMessage().contains("boom"), "错误消息应透出: " + e.getMessage());
    }

    // ---------- McpResourceTool ----------

    @Test
    void mcpResourceToolUriRequired() throws IOException {
        McpClient client = connectedClient(new ScriptedTransport());
        McpResourceTool tool = new McpResourceTool(client);
        assertEquals("srv_read_resource", tool.spec().name());
        // 空清单分支(notes/243 G47,round 307):resources+templates 全空 → description 含占位文案
        assertTrue(tool.spec().description().contains("(server 未暴露任何资源)"),
                "空清单应含占位文案: " + tool.spec().description());
        ToolException e = assertThrows(ToolException.class,
                () -> tool.invoke(ctx(), JsonNodeFactory.instance.objectNode()));
        assertEquals("参数 uri 必填", e.getMessage());
    }

    @Test
    void mcpResourceToolInvokeReadsTextAndSkipsBinary() throws Exception {
        ScriptedTransport transport = new ScriptedTransport();
        McpClient client = connectedClient(transport);
        McpResourceTool tool = new McpResourceTool(client);
        // 一个 text 块 + 一个 blob 块:非文本跳过并标注(readResource 契约)
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":6,\"result\":{\"contents\":["
                + "{\"uri\":\"docs://a\",\"text\":\"hello\"},"
                + "{\"uri\":\"docs://b\",\"blob\":\"aGk=\"}]}}");
        ToolResult r = tool.invoke(ctx(),
                JsonNodeFactory.instance.objectNode().put("uri", "docs://a"));
        assertTrue(r.content().contains("hello"), "text 块应保留: " + r.content());
        assertTrue(r.content().contains("跳过") || r.content().contains("skipped"),
                "非文本块应标注跳过: " + r.content());
    }

    // ---------- McpPromptTool ----------

    @Test
    void mcpPromptToolNameRequiredAndReadOnly() throws IOException {
        McpClient client = connectedClient(new ScriptedTransport());
        McpPromptTool tool = new McpPromptTool(client);
        assertEquals("srv_get_prompt", tool.spec().name());
        // 空清单分支(notes/243 G47,round 307):prompts 全空 → description 含占位文案
        assertTrue(tool.spec().description().contains("(server 未暴露任何提示词)"),
                "空清单应含占位文案: " + tool.spec().description());
        assertTrue(tool.spec().readOnly(), "模板是 server 公开内容 → 只读自动放行(notes/21 §4)");
        ToolException e = assertThrows(ToolException.class,
                () -> tool.invoke(ctx(), JsonNodeFactory.instance.objectNode()));
        assertEquals("参数 name 必填", e.getMessage());
    }

    @Test
    void mcpPromptToolNonObjectArgumentsDowngradesToNull() throws Exception {
        // arguments 非对象(如传成字符串)→ 按"无参数"处理,不报错(javadoc 契约)
        ScriptedTransport transport = new ScriptedTransport();
        McpClient client = connectedClient(transport);
        McpPromptTool tool = new McpPromptTool(client);
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":6,\"result\":{\"messages\":["
                + "{\"role\":\"user\",\"content\":{\"type\":\"text\",\"text\":\"rendered\"}}]}}");
        ToolResult r = tool.invoke(ctx(), JsonNodeFactory.instance.objectNode()
                .put("name", "summarize").put("arguments", "oops-not-an-object"));
        assertTrue(r.content().contains("rendered"), "非对象 arguments 不应阻断调用: " + r.content());
    }
}
