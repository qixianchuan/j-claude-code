package dev.jclaudecode.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.jclaudecode.tool.ToolContext;
import dev.jclaudecode.tool.ToolException;
import dev.jclaudecode.tool.ToolRegistry;
import dev.jclaudecode.tool.ToolResult;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayDeque;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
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
        return connectedClient(transport, "srv");
    }

    private static McpClient connectedClient(ScriptedTransport transport, String serverName) throws IOException {
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-03-26\","
                + "\"capabilities\":{\"tools\":{},\"resources\":{},\"prompts\":{}},"
                + "\"serverInfo\":{\"name\":\"" + serverName + "\",\"version\":\"1.0\"}}}");
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[]}}");
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{\"resources\":[]}}");
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":4,\"result\":{\"resourceTemplates\":[]}}");
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":5,\"result\":{\"prompts\":[]}}");
        return McpClient.connect(transport, serverName);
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

    /**
     * R494:注册名净化——server 原始名里的非法字符(空格/中文/点等)替换为 '_',
     * 保证工具名匹配 Anthropic 的 {@code [a-zA-Z0-9_-]{1,128}};null/全非法到空回退 "mcp";
     * server 段截断到 40 字符,全名余量留给工具名。
     */
    @Test
    void registeredToolNameSanitizesIllegalServerChars() {
        assertEquals("a_b_t", dev.jclaudecode.mcp.McpTool.registeredToolName("a b", "t"),
                "空格应替换为 '_'(净化后前缀 a_b + _t)");
        assertEquals("___server_x", dev.jclaudecode.mcp.McpTool.registeredToolName("我的.server", "x"),
                "中文与点都应替换为 '_',合法段保留");
        assertEquals("mcp_x", dev.jclaudecode.mcp.McpTool.registeredToolName(null, "x"),
                "null server 名回退 mcp");
        assertEquals("mcp_x", dev.jclaudecode.mcp.McpTool.registeredToolName("", "x"),
                "空串净化为空 → 回退 mcp");
        assertEquals("clean_t", dev.jclaudecode.mcp.McpTool.registeredToolName("clean", "t"),
                "合法名原样保留");
        assertEquals(40, dev.jclaudecode.mcp.McpTool.sanitizedServerName("s".repeat(60)).length(),
                "server 段截断到 40 字符");
        // 净化碰撞("a b" 与 "a.b" 同为 "a_b"):由 connectMcp 的覆盖警告兜底,注册名本身确定性
        assertEquals(dev.jclaudecode.mcp.McpTool.sanitizedServerName("a b"),
                dev.jclaudecode.mcp.McpTool.sanitizedServerName("a.b"),
                "不同非法字符净化后同键 → 依赖注册冲突警告");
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

    /** 第 31 批：资源/模板清单非空时的 description 生成（含空描述省略括号、模板项）。 */
    private static McpClient connectedClientWithResources(ScriptedTransport transport) throws IOException {
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-03-26\","
                + "\"capabilities\":{\"tools\":{},\"resources\":{},\"prompts\":{}},"
                + "\"serverInfo\":{\"name\":\"srv\",\"version\":\"1.0\"}}}");
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[]}}");
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{\"resources\":["
                + "{\"uri\":\"docs://a\",\"name\":\"Doc A\",\"description\":\"desc A\",\"mimeType\":\"text/plain\"},"
                + "{\"uri\":\"docs://b\",\"name\":\"Doc B\"}]}}");
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":4,\"result\":{\"resourceTemplates\":["
                + "{\"uriTemplate\":\"docs://{id}\",\"name\":\"ById\",\"description\":\"template desc\"},"
                + "{\"uriTemplate\":\"docs://raw/{id}\",\"name\":\"Raw\"}]}}");
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":5,\"result\":{\"prompts\":[]}}");
        return McpClient.connect(transport, "srv");
    }

    @Test
    void mcpResourceToolDescriptionListsResourcesAndTemplates() throws IOException {
        McpClient client = connectedClientWithResources(new ScriptedTransport());
        McpResourceTool tool = new McpResourceTool(client);

        assertEquals("srv_read_resource", tool.spec().name());
        assertEquals("srv", tool.mcpServerName());
        String desc = tool.spec().description();
        assertTrue(desc.contains("docs://a — Doc A (desc A)"), desc);
        assertTrue(desc.contains("docs://b — Doc B\n"), "空描述不应生成空括号: " + desc);
        assertTrue(desc.contains("docs://{id} — ById (template desc)"), desc);
        assertTrue(desc.contains("docs://raw/{id} — Raw\n"), "空模板描述不应生成空括号: " + desc);
        assertFalse(desc.contains("(server 未暴露任何资源)"), desc);
    }

    @Test
    void mcpResourceToolWrapsProtocolErrorAndRejectsBlankUri() throws Exception {
        ScriptedTransport transport = new ScriptedTransport();
        McpClient client = connectedClientWithResources(transport);
        McpResourceTool tool = new McpResourceTool(client);

        ToolException blank = assertThrows(ToolException.class,
                () -> tool.invoke(ctx(), JsonNodeFactory.instance.objectNode().put("uri", "   ")));
        assertEquals("参数 uri 必填", blank.getMessage());

        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":6,\"error\":{\"code\":-32002,\"message\":\"resource not found\"}}");
        ToolException err = assertThrows(ToolException.class,
                () -> tool.invoke(ctx(), JsonNodeFactory.instance.objectNode().put("uri", "docs://missing")));
        assertTrue(err.getMessage().contains("resource not found"), err.getMessage());
    }

    // ---------- McpPromptTool ----------

    @Test
    void mcpPromptToolNameRequiredAndReadOnly() throws IOException {
        McpClient client = connectedClient(new ScriptedTransport());
        McpPromptTool tool = new McpPromptTool(client);
        assertEquals("srv_get_prompt", tool.spec().name());
        assertEquals("srv", tool.mcpServerName());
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

    // ---------- 第 34 批：McpTool 注册/注销/归属与 McpPromptTool 清单/参数透传 ----------

    private static McpClient connectedClientWithPrompts(ScriptedTransport transport) throws IOException {
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-03-26\","
                + "\"capabilities\":{\"tools\":{},\"resources\":{},\"prompts\":{}},"
                + "\"serverInfo\":{\"name\":\"srv\",\"version\":\"1.0\"}}}");
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[]}}");
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{\"resources\":[]}}");
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":4,\"result\":{\"resourceTemplates\":[]}}");
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":5,\"result\":{\"prompts\":["
                + "{\"name\":\"summarize\",\"description\":\"desc summarized\"},"
                + "{\"name\":\"plain\"}]}}");
        return McpClient.connect(transport, "srv");
    }

    @Test
    void registeredToolNameHandlesNullBlankBoundaryCharsAndLengthBudget() {
        assertEquals("srv_unnamed", McpTool.registeredToolName("srv", null));
        assertEquals("srv_unnamed", McpTool.registeredToolName("srv", "  "));
        assertEquals("srv_azAZ09_-", McpTool.registeredToolName("srv", "azAZ09_-"),
                "边界合法字符应原样保留");
        assertEquals("srv___", McpTool.registeredToolName("srv", "@@"),
                "每个非法字符逐个替换为下划线（含 server 与 tool 间分隔符）");

        String longName = McpTool.registeredToolName("s".repeat(60), "t".repeat(200));
        assertEquals(McpTool.MAX_REGISTERED_NAME, longName.length(), "总长封顶 128");
        assertTrue(longName.startsWith("s".repeat(40) + "_"), longName);
        assertTrue(longName.endsWith("t".repeat(87)), longName);
        assertEquals(40, McpTool.sanitizedServerName("s".repeat(40)).length(), "正好 40 不截断");
        assertEquals(40, McpTool.sanitizedServerName("s".repeat(41)).length(), "超过 40 截断");
    }

    @Test
    void serverNameOfCoversAllMcpAdaptersAndNonMcp() throws IOException {
        McpClient client = connectedClient(new ScriptedTransport());
        McpTool mcpTool = new McpTool(client, new McpClient.ToolSpec("echo", "d",
                JsonNodeFactory.instance.objectNode()));
        McpResourceTool resourceTool = new McpResourceTool(client);
        McpPromptTool promptTool = new McpPromptTool(client);

        assertEquals("srv", mcpTool.mcpServerName());
        assertEquals("srv", McpTool.serverNameOf(mcpTool));
        assertEquals("srv", McpTool.serverNameOf(resourceTool));
        assertEquals("srv", McpTool.serverNameOf(promptTool));
        assertNull(McpTool.serverNameOf(null));
        dev.jclaudecode.tool.Tool plain = new dev.jclaudecode.tool.Tool() {
            @Override
            public dev.jclaudecode.tool.ToolSpec spec() {
                return new dev.jclaudecode.tool.ToolSpec("plain", "d", null, true, false);
            }

            @Override
            public ToolResult invoke(ToolContext ctx, JsonNode input) {
                return ToolResult.of("ok");
            }
        };
        assertNull(McpTool.serverNameOf(plain), "非 MCP 适配器归属应为 null");
    }

    @Test
    void registerWarnOnCollisionCoversCrossAndSameServerAndUnregister() throws IOException {
        McpClient clientA = connectedClient(new ScriptedTransport(), "a b");
        McpClient clientB = connectedClient(new ScriptedTransport(), "a.b");
        ObjectNode schema = JsonNodeFactory.instance.objectNode();
        McpTool toolA = new McpTool(clientA, new McpClient.ToolSpec("x", "d1", schema));
        McpTool toolB = new McpTool(clientB, new McpClient.ToolSpec("x", "d2", schema));
        ToolRegistry registry = new ToolRegistry();

        PrintStream previousErr = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        try {
            System.setErr(new PrintStream(captured, true, StandardCharsets.UTF_8));
            McpTool.registerWarnOnCollision(registry, "a b", toolA);
            assertTrue(captured.toString(StandardCharsets.UTF_8).isEmpty(),
                    "首次注册无碰撞不应告警");
            McpTool.registerWarnOnCollision(registry, "a.b", toolB);
            String crossWarn = captured.toString(StandardCharsets.UTF_8);
            assertTrue(crossWarn.contains("MCP 工具注册名 a_b_x 发生碰撞"), crossWarn);
            assertTrue(crossWarn.contains("前缀净化后冲突"), crossWarn);
            assertTrue(crossWarn.contains("a b") && crossWarn.contains("a.b"), crossWarn);
            assertSame(toolB, registry.get("a_b_x"), "后注册覆盖先注册");

            captured.reset();
            McpTool same1 = new McpTool(clientA, new McpClient.ToolSpec("y.z", "d", schema));
            McpTool same2 = new McpTool(clientA, new McpClient.ToolSpec("y_z", "d", schema));
            McpTool.registerWarnOnCollision(registry, "a b", same1);
            McpTool.registerWarnOnCollision(registry, "a b", same2);
            String sameWarn = captured.toString(StandardCharsets.UTF_8);
            assertTrue(sameWarn.contains("同一 server"), sameWarn);
            assertTrue(sameWarn.contains("内两个工具净化后同名"), sameWarn);

            assertTrue(McpTool.unregister(registry, "a b", "y_z"), "按净化名注销应成功");
            assertNull(registry.get("a_b_y_z"));
            assertFalse(McpTool.unregister(registry, "a b", "y_z"), "重复注销应返回 false");
        } finally {
            System.setErr(previousErr);
        }
    }

    @Test
    void mcpPromptToolDescriptionListsPromptsAndForwardsObjectArguments() throws Exception {
        ScriptedTransport transport = new ScriptedTransport();
        McpClient client = connectedClientWithPrompts(transport);
        McpPromptTool tool = new McpPromptTool(client);

        String desc = tool.spec().description();
        assertTrue(desc.contains("- summarize — desc summarized"), desc);
        assertTrue(desc.contains("- plain\n"), "空描述不生成分隔符: " + desc);
        assertFalse(desc.contains("(server 未暴露任何提示词)"), desc);

        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":6,\"result\":{\"messages\":["
                + "{\"role\":\"user\",\"content\":{\"type\":\"text\",\"text\":\"rendered-with-args\"}}]}}");
        ObjectNode input = JsonNodeFactory.instance.objectNode().put("name", "summarize");
        input.putObject("arguments").put("topic", "x");
        ToolResult result = tool.invoke(ctx(), input);
        assertTrue(result.content().contains("rendered-with-args"), result.content());
        String sent = transport.sent.get(transport.sent.size() - 1);
        assertTrue(sent.contains("\"arguments\""), "对象 arguments 应透传: " + sent);
        assertTrue(sent.contains("\"topic\":\"x\""), "对象 arguments 内容应保留: " + sent);

        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":7,\"error\":"
                + "{\"code\":-32000,\"message\":\"prompt missing\"}}");
        ToolException ex = assertThrows(ToolException.class,
                () -> tool.invoke(ctx(), JsonNodeFactory.instance.objectNode().put("name", "missing")));
        assertTrue(ex.getMessage().contains("prompt missing"), ex.getMessage());
    }
}
