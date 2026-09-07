package dev.jclaudecode.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** JSON-RPC 2.0 客户端测试(notes/15 §1):id 关联/通知忽略/error 帧。 */
class JsonRpcClientTest {

    @Test
    void callMatchesRequestResponseById() throws Exception {
        ScriptedTransport transport = new ScriptedTransport();
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"ok\":true,\"value\":7}}");
        JsonRpcClient client = new JsonRpcClient(transport);

        JsonNode result = client.call("tools/list", null);

        assertEquals(1, transport.sent.size());
        JsonNode request = FeedbackTransport.MAPPER.readTree(transport.sent.get(0));
        assertEquals("2.0", request.path("jsonrpc").asText());
        assertEquals(1, request.path("id").asInt());
        assertEquals("tools/list", request.path("method").asText());
        assertTrue(result.path("ok").asBoolean());
        assertEquals(7, result.path("value").asInt());
    }

    @Test
    void callIgnoresNotificationAndUnrelatedIds() throws Exception {
        ScriptedTransport transport = new ScriptedTransport();
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/foo\"}");          // 通知:无 id
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":5,\"result\":{\"other\":true}}");       // 其它 id
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"mine\":true}}");        // 匹配
        JsonRpcClient client = new JsonRpcClient(transport);

        JsonNode result = client.call("ping", null);

        assertTrue(result.path("mine").asBoolean());
    }

    @Test
    void callSurfacesErrorFrame() {
        ScriptedTransport transport = new ScriptedTransport();
        transport.responses.add(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{\"code\":-32602,\"message\":\"invalid params\"}}");
        JsonRpcClient client = new JsonRpcClient(transport);

        McpProtocolException ex = assertThrows(McpProtocolException.class, () -> client.call("tools/call", null));
        assertTrue(ex.getMessage().contains("-32602"));
        assertTrue(ex.getMessage().contains("invalid params"));
    }

    @Test
    void notifySendsWithoutId() throws Exception {
        ScriptedTransport transport = new ScriptedTransport();
        JsonRpcClient client = new JsonRpcClient(transport);

        client.notify("notifications/initialized", null);

        JsonNode sent = FeedbackTransport.MAPPER.readTree(transport.sent.get(0));
        assertEquals("notifications/initialized", sent.path("method").asText());
        assertFalse(sent.has("id"));
        assertNotNull(sent.path("jsonrpc").asText());
    }

    @Test
    void nullResponseLineTreatedAsStreamEof() {
        // 传输返回 null 表示流已关闭:必须转成 IOException。
        // 修复前 readTree(null) 抛的是 IllegalArgumentException(未检查),会穿透 catch (IOException)。
        Transport eofTransport = new Transport() {
            @Override
            public void send(String jsonLine) {
            }

            @Override
            public String receiveLine() {
                return null;
            }

            @Override
            public void close() {
            }
        };
        JsonRpcClient client = new JsonRpcClient(eofTransport);

        IOException ex = assertThrows(IOException.class, () -> client.call("ping", null));

        assertTrue(ex.getMessage().contains("空响应"));
    }

    @Test
    void malformedFramesAndEmptyLinesAreSkipped() throws Exception {
        ScriptedTransport transport = new ScriptedTransport();
        transport.responses.add("{这不是合法 JSON");          // 坏帧:解析异常 → 跳过
        transport.responses.add("");                          // 空行:readTree 得 MissingNode(无 id)→ 跳过
        transport.responses.add("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"ok\":true,\"value\":9}}"); // 匹配帧
        JsonRpcClient client = new JsonRpcClient(transport);

        JsonNode result = client.call("tools/list", null);

        assertTrue(result.path("ok").asBoolean());
        assertEquals(9, result.path("value").asInt());
    }
}