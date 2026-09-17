package dev.jclaudecode.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** MCP 客户端测试(notes/15 §2):握手/工具列表/调用/失败语义(内存反馈传输)。 */
class McpClientTest {

    @Test
    void connectShakesHandAndListsTools() throws Exception {
        FeedbackTransport transport = new FeedbackTransport();
        McpClient client = McpClient.connect(transport, "filesystem");

        assertEquals("filesystem", client.serverName());
        assertEquals(2, client.tools().size());
        assertEquals("echo", client.tools().get(0).name());
        assertEquals("echo text", client.tools().get(0).description());
        // 握手序列:initialize 请求 + initialized 通知
        assertEquals("initialize", FeedbackTransport.MAPPER.readTree(transport.sent.get(0)).path("method").asText());
        JsonNode notify = FeedbackTransport.MAPPER.readTree(transport.sent.get(1));
        assertEquals("notifications/initialized", notify.path("method").asText());
        assertTrue(!notify.has("id"));
    }

    @Test
    void callToolReturnsFlattenedText() throws Exception {
        McpClient client = McpClient.connect(new FeedbackTransport(), "fake");

        String result = client.callTool("echo", JsonNodeFactory.instance.objectNode().put("text", "hi"));

        assertEquals("echo:hi", result);
    }

    @Test
    void callToolSurfacesIsError() throws Exception {
        McpClient client = McpClient.connect(new FeedbackTransport(), "fake");

        McpProtocolException ex = assertThrows(McpProtocolException.class,
                () -> client.callTool("fail", JsonNodeFactory.instance.objectNode()));
        assertTrue(ex.getMessage().contains("boom"));
    }

    @Test
    void flattenTextSkipsNonTextBlocks() {
        JsonNode result = JsonNodeFactory.instance.objectNode()
                .set("content", JsonNodeFactory.instance.arrayNode()
                        .add(JsonNodeFactory.instance.objectNode().put("type", "resource").put("text", "ignored"))
                        .add(JsonNodeFactory.instance.objectNode().put("type", "text").put("text", "line1"))
                        .add(JsonNodeFactory.instance.objectNode().put("type", "text").put("text", "line2")));
        assertEquals("line1\nline2", McpClient.flattenText(result));
    }

    @Test
    void unknownMethodSurfacesErrorFrame() throws Exception {
        // 通过 JsonRpcClient 直接验证 error 帧路径(避免 connect 流程依赖工具列表)
        ScriptedTransport transport = new ScriptedTransport();
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{\"code\":-32601,\"message\":\"method not found\"}}");
        JsonRpcClient client = new JsonRpcClient(transport);
        assertThrows(McpProtocolException.class, () -> client.call("tools/unknown", null));
    }

    /**
     * R514:/mcp 面板可观测性 —— 失败的 rpcCall 记录最近错误(方法+原因),
     * 成功调用即清空;describe() 含 server 名/状态/清单规模/延迟。
     */
    @Test
    void lastErrorRecordedOnFailureAndClearedOnSuccess() throws Exception {
        ScriptedTransport transport = new ScriptedTransport();
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-03-26\","
                + "\"capabilities\":{\"tools\":{}}}}");
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[]}}");
        McpClient client = McpClient.connect(transport, "fake");

        // 失败:协议层 error 帧(McpProtocolException 是 IOException 子类,被 rpcCall 记录)
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":3,\"error\":{\"code\":-32601,"
                + "\"message\":\"method not found: tools/unknown\"}}");
        assertThrows(McpProtocolException.class,
                () -> client.callTool("nope", JsonNodeFactory.instance.objectNode()));
        String desc = client.describe();
        assertTrue(desc.contains("[fake] 已连接"), desc);
        assertTrue(desc.contains("最近错误: tools/call"), desc);
        assertTrue(desc.contains("工具 0"), desc);

        // 成功:错误清空,面板回到"正常"
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":4,\"result\":{\"content\":"
                + "[{\"type\":\"text\",\"text\":\"pong\"}]}}");
        assertEquals("pong", client.callTool("echo", JsonNodeFactory.instance.objectNode()));
        assertFalse(client.describe().contains("最近错误"), client.describe());
        assertTrue(client.describe().contains("最近调用 "), "成功调用后应显示延迟: " + client.describe());
    }

    @Test
    void connectClosesTransportWhenHandshakeFails() {
        // 握手失败必须关闭传输:否则 stdio 残留子进程 / HTTP 残留会话(审查 round 28 修复)
        boolean[] closed = {false};
        Transport failing = new Transport() {
            @Override
            public void send(String jsonLine) {
            }

            @Override
            public String receiveLine() throws IOException {
                throw new IOException("boom: 握手失败");
            }

            @Override
            public void close() {
                closed[0] = true;
            }
        };

        assertThrows(IOException.class, () -> McpClient.connect(failing, "filesystem"));

        assertTrue(closed[0], "握手失败后传输必须被关闭");
    }

    @Test
    void templatesListErrorIsTolerated() throws Exception {
        ScriptedTransport transport = new ScriptedTransport();
        // 握手:initialize(能力声明 resources + prompts)
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-03-26\","
                + "\"capabilities\":{\"tools\":{},\"resources\":{},\"prompts\":{}}}}");
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":"
                + "{\"tools\":[{\"name\":\"echo\",\"description\":\"echo text\"}]}}");
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":3,\"result\":"
                + "{\"resources\":[{\"uri\":\"docs://readme\",\"name\":\"readme\"}]}}");
        // 模板列表返回 error 帧:McpClient 必须容忍(模板非必须),不影响握手与 prompts
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":4,\"error\":"
                + "{\"code\":-32601,\"message\":\"method not found: resources/templates/list\"}}");
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":5,\"result\":"
                + "{\"prompts\":[{\"name\":\"summarize\"}]}}");

        McpClient client = McpClient.connect(transport, "fake");

        assertTrue(client.hasResources());
        assertEquals(1, client.resources().size());
        assertTrue(client.resourceTemplates().isEmpty(), "error 帧被吞掉 → 模板为空");
        assertEquals(1, client.prompts().size());
        assertEquals("summarize", client.prompts().get(0).name());
    }
}