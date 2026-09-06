package dev.jclaudecode.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
}