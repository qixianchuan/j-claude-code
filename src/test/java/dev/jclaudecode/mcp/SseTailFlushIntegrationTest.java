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
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * SSE 流尾残帧冲刷的集成测试(审查 §1 #9,round 491)。
 *
 * <p><b>回归背景</b>:{@link SseFrameParser#hasPartialFrame()} 判"流尾还有半帧"的能力
 * 一直存在,但<b>全仓没有任何生产调用点</b>(只有单测在用)——于是旧协议 GET 流在
 * server 断流前若没给最后一个事件补上结束空行,那条消息就被<b>静默丢弃</b>,
 * 表现为偶发丢最后一个响应。
 *
 * <p><b>本测试怎么钉住"接线"而不是"能力"</b>:单测只能证明
 * {@link SseFrameParser#flush()} 本身对,证明不了 {@code HttpTransport} 真的调了它。
 * 故这里造一个旧协议 server:握手第一步(initialize)回完整帧,
 * <b>最后一步(tools/list)的响应帧故意不补结束空行,紧接着关闭 GET 流</b>。
 * 若传输层没有冲刷残帧,{@code readLegacyEvent} 会在 EOF 处抛
 * {@code "MCP 旧协议 SSE 流已关闭"} → 握手失败;冲刷生效则握手正常完成。
 */
class SseTailFlushIntegrationTest {

    private static HttpServer server;
    private static String startUrl;
    private static volatile OutputStream sseOut;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @BeforeAll
    static void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/", SseTailFlushIntegrationTest::handleRoot);
        server.createContext("/messages", SseTailFlushIntegrationTest::handleMessages);
        server.start();
        startUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
    }

    @AfterAll
    static void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    private static void handleRoot(HttpExchange exchange) throws IOException {
        if ("POST".equals(exchange.getRequestMethod())) {
            exchange.sendResponseHeaders(405, -1);
            exchange.close();
            return;
        }
        exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
        exchange.sendResponseHeaders(200, 0);
        sseOut = exchange.getResponseBody();
        // endpoint 事件补了结束空行(正常帧)
        sseOut.write("event: endpoint\ndata: /messages\n\n".getBytes(StandardCharsets.UTF_8));
        sseOut.flush();
        // 保持连接打开,后续响应由 POST handler 推送
    }

    private static void handleMessages(HttpExchange exchange) throws IOException {
        byte[] body = exchange.getRequestBody().readAllBytes();
        JsonNode request = MAPPER.readTree(body);
        if (!request.has("id")) {
            // notifications/initialized:无 id,202 即回执
            exchange.sendResponseHeaders(202, -1);
            exchange.close();
            return;
        }
        String method = request.path("method").asText();
        var response = MAPPER.createObjectNode();
        response.put("jsonrpc", "2.0");
        response.put("id", request.path("id").asInt());
        if ("initialize".equals(method)) {
            var result = response.putObject("result");
            result.put("protocolVersion", "2025-03-26");
            result.putObject("capabilities").putObject("tools");
            result.putObject("serverInfo").put("name", "tail-flush").put("version", "1.0");
        } else if ("tools/list".equals(method)) {
            var tools = response.putObject("result").putArray("tools");
            var echo = tools.addObject();
            echo.put("name", "echo");
            echo.put("description", "echo");
            echo.putObject("inputSchema").put("type", "object");
        } else {
            response.putObject("error").put("code", -32601).put("message", "unknown: " + method);
        }
        exchange.sendResponseHeaders(202, -1);
        exchange.close();

        boolean last = "tools/list".equals(method);
        // 关键:最后一帧故意不写结束空行 —— 模拟"server 断流前没补空行"
        String frame = "event: message\ndata: " + response + (last ? "\n" : "\n\n");
        OutputStream out = sseOut;
        if (out != null) {
            out.write(frame.getBytes(StandardCharsets.UTF_8));
            out.flush();
            if (last) {
                out.close(); // 断流:残帧就压在流尾,只能靠冲刷取回
            }
        }
    }

    /** 流尾残帧必须被冲刷出来 —— 否则 tools/list 的响应静默丢失,握手失败。 */
    @Test
    void residualTailFrameIsFlushedInsteadOfLost() throws Exception {
        HttpTransport transport = new HttpTransport(startUrl, java.util.Map.of());
        try (McpClient client = McpClient.connect(transport, "tail-flush")) {
            assertEquals(HttpTransport.Mode.LEGACY, transport.mode(), "应降级为旧协议");
            assertEquals(1, client.tools().size(),
                    "tools/list 的响应帧压在流尾,必须靠 flush() 取回(审查 §1 #9)");
            assertEquals("echo", client.tools().get(0).name());
        }
    }
}
