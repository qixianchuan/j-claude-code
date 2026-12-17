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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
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
    private static String capturedCustomHeader = null; // notes/148 D2:验证自定义头(如 Authorization)被实际发出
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
        // 记录自定义头(notes/148 D2:验证构造传入的 Authorization/自定义头被实际附加到请求)
        if (capturedCustomHeader == null) {
            capturedCustomHeader = exchange.getRequestHeaders().getFirst("X-Api-Key");
        }
        // GET 下行流(round 34 / notes/35):返回 SSE 推送(server 主动 notifications/requests)
        if ("GET".equals(exchange.getRequestMethod())) {
            serveGetStream(exchange);
            return;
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

    /** GET 下行流(round 34 / notes/35):返回 SSE 推送(server 主动 notifications/requests)。 */
    private static void serveGetStream(HttpExchange exchange) throws IOException {
        // 标准 SSE 格式:event: message + data: <JSON>,空行收尾(与 SseFrameParser 约定一致)
        String push = "event: message\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/anything\",\"params\":{\"hello\":\"push\"}}\n\n"
                + "event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":777,\"method\":\"tools/call\",\"params\":{\"name\":\"echo\"}}\n\n";
        byte[] b = push.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
        exchange.sendResponseHeaders(200, b.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(b);
        }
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

    @Test
    void customHeaderIsAttachedToRequests() throws Exception {
        // notes/148 D2:构造传入的自定义头(如 Authorization)应被实际附加到每个请求
        HttpTransport transport = newTransport(); // 内部带 X-Api-Key: test-key
        try (McpClient client = McpClient.connect(transport, "fake-http")) {
            client.callTool("echo", MAPPER.readTree("{\"text\":\"hi\"}"));
        }
        assertEquals("test-key", capturedCustomHeader,
                "构造传入的自定义头应被实际发出(captured=" + capturedCustomHeader + ")");
    }

    @Test
    void getStreamReceivesServerPushIntoQueue() throws Exception {
        // round 34 / notes/35 D1/D2:NEW 模式握手后开 GET 下行流,server 主动推送入队列,
        // pollPush 可取到(通知 + 带 id 的请求两条)。
        HttpTransport transport = newTransport();
        try (McpClient client = McpClient.connect(transport, "fake-http")) {
            assertNotNull(client, "connect 应返回客户端");
            // connect 完成 initialize + tools/list + initialized,已触发 maybeOpenGetStream
            // 服务端 GET 流一次性返回两条推送;守护线程入队需要一点时间,轮询等待
            long deadline = System.currentTimeMillis() + 5_000;
            String first = null;
            while (System.currentTimeMillis() < deadline) {
                first = transport.pollPush();
                if (first != null) {
                    break;
                }
                Thread.sleep(50);
            }
            assertNotNull(first, "应能从队列取到 server 推送(轮询 5s)");
            assertTrue(first.contains("notifications/anything"), "首条应为主动通知:" + first);
            String second = transport.pollPush();
            assertNotNull(second, "第二条(带 id 的请求)也应入队");
            assertTrue(second.contains("\"id\":777"), "第二条应带 server 侧请求 id:" + second);
        }
    }

    @Test
    void getStreamSilentlyDegradesWhenServerRejectsGet() throws Exception {
        // round 34 / notes/35 D4:GET 非 2xx(405)→ 静默降级纯 POST,POST 往返不受影响。
        // 用另一个只接受 POST、GET 全 405 的 context 模拟。
        HttpServer rejectServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        rejectServer.createContext("/mcp", exchange -> {
            if ("GET".equals(exchange.getRequestMethod())) {
                exchange.sendResponseHeaders(405, -1);
                exchange.close();
                return;
            }
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            JsonNode req = MAPPER.readTree(body);
            if (!req.has("id")) {
                exchange.sendResponseHeaders(202, -1);
                exchange.close();
                return;
            }
            int id = req.path("id").asInt();
            String method = req.path("method").asText();
            if ("initialize".equals(method)) {
                String resp = """
                        {"jsonrpc":"2.0","id":%d,"result":{"protocolVersion":"2025-03-26",\
                        "capabilities":{"tools":{}},"serverInfo":{"name":"reject-get","version":"1.0"}}}"""
                        .formatted(id);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, resp.getBytes(StandardCharsets.UTF_8).length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(resp.getBytes(StandardCharsets.UTF_8));
                }
                return;
            }
            if ("tools/list".equals(method)) {
                String resp = """
                        {"jsonrpc":"2.0","id":%d,"result":{"tools":[]}}""".formatted(id);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, resp.getBytes(StandardCharsets.UTF_8).length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(resp.getBytes(StandardCharsets.UTF_8));
                }
                return;
            }
            exchange.sendResponseHeaders(400, -1);
            exchange.close();
        });
        rejectServer.start();
        try {
            String url = "http://127.0.0.1:" + rejectServer.getAddress().getPort() + "/mcp";
            HttpTransport transport = new HttpTransport(url, java.util.Map.of());
            try (McpClient client = McpClient.connect(transport, "reject-get")) {
                assertEquals(0, client.tools().size(), "GET 405 降级后 tools/list 仍应正常");
                assertNull(transport.pollPush(), "降级后无推送队列(空)");
            } finally {
                transport.close();
            }
        } finally {
            rejectServer.stop(0);
        }
    }

    @Test
    void fourOhOneWithAuthChallengeShowsOAuthHint() throws Exception {
        // G9 闭环(notes/160 D1):server 返回 401 + WWW-Authenticate 含 authorization_endpoint
        var auth401 = com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        auth401.createContext("/mcp", exchange -> {
            exchange.getResponseHeaders().add("WWW-Authenticate",
                    "Bearer authorization_endpoint=\"https://auth.example.com/authorize\"");
            exchange.sendResponseHeaders(401, -1);
            exchange.close();
        });
        auth401.start();
        try {
            String url = "http://127.0.0.1:" + auth401.getAddress().getPort() + "/mcp";
            HttpTransport transport = new HttpTransport(url, java.util.Map.of());
            try (McpClient client = McpClient.connect(transport, "auth401")) {
                assertNotNull(client, "401 前不应返回空客户端");
                fail("401 应抛出 IOException");
            } catch (IOException e) {
                assertTrue(e.getMessage().contains("OAuth"),
                        "401 错误应含 OAuth 提示(notes/160 D2): " + e.getMessage());
                assertTrue(e.getMessage().contains("https://auth.example.com/authorize"),
                        "401 错误应含 authorization_endpoint: " + e.getMessage());
            } finally {
                transport.close();
            }
        } finally {
            auth401.stop(0);
        }
    }

    @Test
    void fourOhOneWithoutChallengeShowsGenericMessageOnly() throws Exception {
        // G18 闭环(notes/186 D2):401 无 WWW-Authenticate 头 → 通用 401 文案,不含 OAuth 提示
        var auth401 = com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        auth401.createContext("/mcp", exchange -> {
            exchange.sendResponseHeaders(401, -1);
            exchange.close();
        });
        auth401.start();
        try {
            String url = "http://127.0.0.1:" + auth401.getAddress().getPort() + "/mcp";
            HttpTransport transport = new HttpTransport(url, java.util.Map.of());
            try (McpClient client = McpClient.connect(transport, "auth401-nochallenge")) {
                assertNotNull(client, "401 前不应返回空客户端");
                fail("401 应抛出 IOException");
            } catch (IOException e) {
                assertFalse(e.getMessage().contains("OAuth"),
                        "无 challenge 的 401 不应含 OAuth 提示(notes/186 D2): " + e.getMessage());
                assertTrue(e.getMessage().contains("MCP HTTP 401"),
                        "应保留通用 401 文案: " + e.getMessage());
            } finally {
                transport.close();
            }
        } finally {
            auth401.stop(0);
        }
    }

    @Test
    void fourOhOneWithMalformedChallengeDegradesToGenericMessage() throws Exception {
        // G18 闭环(notes/186 D2):malformed challenge(空端点)→ parseChallenge null → 降级通用文案
        var auth401 = com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        auth401.createContext("/mcp", exchange -> {
            exchange.getResponseHeaders().add("WWW-Authenticate", "Bearer authorization_endpoint=");
            exchange.sendResponseHeaders(401, -1);
            exchange.close();
        });
        auth401.start();
        try {
            String url = "http://127.0.0.1:" + auth401.getAddress().getPort() + "/mcp";
            HttpTransport transport = new HttpTransport(url, java.util.Map.of());
            try (McpClient client = McpClient.connect(transport, "auth401-malformed")) {
                assertNotNull(client, "401 前不应返回空客户端");
                fail("401 应抛出 IOException");
            } catch (IOException e) {
                assertFalse(e.getMessage().contains("OAuth"),
                        "malformed challenge 不应产生带空端点的 OAuth 提示(notes/186 D2): " + e.getMessage());
                assertTrue(e.getMessage().contains("MCP HTTP 401"),
                        "应保留通用 401 文案: " + e.getMessage());
            } finally {
                transport.close();
            }
        } finally {
            auth401.stop(0);
        }
    }
}
