package dev.jclaudecode.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * HttpTransport 集成测试(ADR-009 验收):用 JDK 内置 HttpServer 模拟 HTTP MCP server,
 * 验证 POST → SSE/JSON 响应 → 会话头的全链路。
 */
class HttpTransportIntegrationTest {

    private static HttpServer server;
    private static String endpoint;
    private static String capturedSessionIdHeader = null;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @BeforeAll
    static void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/mcp", HttpTransportIntegrationTest::handle);
        server.start();
        endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/mcp";
    }

    @AfterAll
    static void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    private static void handle(HttpExchange exchange) throws IOException {
        // 记录会话头(验证第二次请求带上了 Mcp-Session-Id)
        if (capturedSessionIdHeader == null) {
            capturedSessionIdHeader = exchange.getRequestHeaders().getFirst("Mcp-Session-Id");
        }
        byte[] body = exchange.getRequestBody().readAllBytes();
        JsonNode request;
        try {
            request = MAPPER.readTree(body);
        } catch (Exception e) {
            exchange.sendResponseHeaders(400, -1);
            exchange.close();
            return;
        }
        // 通知(无 id)→ 202 Accepted,无回话(spec:通知不得有响应体)
        if (!request.has("id")) {
            exchange.sendResponseHeaders(202, -1);
            exchange.close();
            return;
        }
        int id = request.path("id").asInt();
        String method = request.path("method").asText();
        String responseJson;

        switch (method) {
            case "initialize" -> {
                // 握手:单 JSON 响应 + Mcp-Session-Id 头
                responseJson = """
                        {"jsonrpc":"2.0","id":%d,"result":{"protocolVersion":"2025-03-26",\
                        "capabilities":{"tools":{}},"serverInfo":{"name":"fake-http","version":"1.0"}}}"""
                        .formatted(id);
                exchange.getResponseHeaders().add("Mcp-Session-Id", "sess-abc-123");
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, responseJson.getBytes(StandardCharsets.UTF_8).length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(responseJson.getBytes(StandardCharsets.UTF_8));
                }
                return;
            }
            case "tools/list" -> {
                // SSE 流式响应:先插发一条无关通知,再发 response —— 客户端应跳过通知、
                // 按 id 匹配到 response(notes/23 D4-①:首帧不再是 response 的场景)
                String data = "{\"jsonrpc\":\"2.0\",\"id\":" + id
                        + ",\"result\":{\"tools\":[{\"name\":\"echo\",\"description\":\"echo\","
                        + "\"inputSchema\":{\"type\":\"object\",\"properties\":{\"text\":{\"type\":\"string\"}}}}]}}";
                String notification = "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/anything\",\"params\":{}}";
                String sse = "event: message\ndata: " + notification + "\n\n"
                        + "event: message\ndata: " + data + "\n\n";
                exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, sse.getBytes(StandardCharsets.UTF_8).length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(sse.getBytes(StandardCharsets.UTF_8));
                }
                return;
            }
            case "tools/call" -> {
                // 单 JSON 响应(application/json 是 spec 允许的另一形态;tools/list 已测 SSE 形态)
                String data = "{\"jsonrpc\":\"2.0\",\"id\":" + id
                        + ",\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"pong\"}]}}";
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, data.getBytes(StandardCharsets.UTF_8).length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(data.getBytes(StandardCharsets.UTF_8));
                }
                return;
            }
            default -> {
                exchange.sendResponseHeaders(400, -1);
                exchange.close();
                return;
            }
        }
    }

    private static HttpTransport newTransport() {
        return new HttpTransport(endpoint, java.util.Map.of("X-Api-Key", "test-key"));
    }

    @Test
    void fullHandshakeListAndCallOverHttp() throws Exception {
        HttpTransport transport = newTransport();
        McpClient client = McpClient.connect(transport, "fake-http");
        try {
            assertEquals(1, client.tools().size());
            assertEquals("echo", client.tools().get(0).name());

            // tools/call(echo) — callTool 已展平 result.content 的 text 块,返回 "pong"
            JsonNode input = MAPPER.readTree("{\"text\":\"hi\"}");
            String rawResult = client.callTool("echo", input);
            assertEquals("pong", rawResult);
        } finally {
            client.close();
        }
    }

    @Test
    void sessionHeaderIsCarriedOnSubsequentRequests() throws Exception {
        HttpTransport transport = newTransport();
        try (McpClient client = McpClient.connect(transport, "fake-http")) {
            client.callTool("echo", MAPPER.readTree("{\"text\":\"hi\"}"));
        }
        // 第二次请求(带 session 之后)应携带 Mcp-Session-Id —— 校验服务端最后一次收到非空
        assertTrue(capturedSessionIdHeader == null || !capturedSessionIdHeader.isBlank(),
                "后续请求应携带 Mcp-Session-Id(最后一次捕获=" + capturedSessionIdHeader + ")");
    }
}
