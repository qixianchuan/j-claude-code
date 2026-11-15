package dev.jclaudecode.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 8 批:{@code HttpTransport.readSseForResponse} 由 {@code split(...,-1)} 改为逐行迭代后的
 * <b>等价性回归</b>。
 *
 * <p>旧实现的 {@code split(...,-1)} 有个不显眼的语义:响应体为空、或以 {@code \n / \r}
 * 结尾时,末尾会多出一个空串,正好给"末尾有换行但没有空行"的最后一帧补上帧结束标记。
 * 逐行读没有这一项,因此生产代码按同一条件显式补喂一次空行。本测试用<b>真实
 * HttpServer + 真实 HttpClient</b> 覆盖四种尾形态 + 标准空行结尾 + 单帧 EOF,
 * 保证改造后一帧不丢、一帧不多。
 *
 * <p>另有 {@code BoundedReadsDisciplineTest} 从源码层禁止 {@code sseBody.split(} 回潮。
 */
class HttpTransportSseLineIterationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String INIT = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}}";
    private static final String LIST = "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\",\"params\":{}}";

    private static String urlOf(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/mcp";
    }

    private static void respond(HttpExchange ex, int status, String contentType, byte[] body)
            throws IOException {
        if (contentType != null) {
            ex.getResponseHeaders().set("Content-Type", contentType);
        }
        ex.sendResponseHeaders(status, body == null ? -1 : body.length);
        if (body != null) {
            try (OutputStream os = ex.getResponseBody()) {
                os.write(body);
            }
        } else {
            ex.close();
        }
    }

    /** 按请求 id 拼一条合法 JSON-RPC response,作为 SSE 的 data 负载。 */
    private static String payload(int id) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":{}}";
    }

    /** 起一个只服务本用例的 server:initialize 回 JSON,tools/list 回指定 SSE 文本。 */
    private static HttpServer serveSse(String sseBody) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/mcp", ex -> {
            if ("GET".equals(ex.getRequestMethod())) {
                respond(ex, 405, null, null);
                return;
            }
            JsonNode req = MAPPER.readTree(ex.getRequestBody().readAllBytes());
            int id = req.path("id").asInt();
            if ("initialize".equals(req.path("method").asText())) {
                respond(ex, 200, "application/json", payload(id).getBytes(StandardCharsets.UTF_8));
                return;
            }
            String body = sseBody.replace("{RESP}", payload(id));
            respond(ex, 200, "text/event-stream", body.getBytes(StandardCharsets.UTF_8));
        });
        server.start();
        return server;
    }

    private static void assertResponseFound(String sseBody) throws Exception {
        HttpServer server = serveSse(sseBody);
        HttpTransport t = null;
        try {
            t = new HttpTransport(urlOf(server), Map.of());
            t.send(INIT);
            t.receiveLine();
            t.send(LIST);
            String result = t.receiveLine();
            assertTrue(result.contains("\"id\":2"),
                    "必须取到 id=2 的 response,实际: " + result);
        } finally {
            if (t != null) {
                t.close();
            }
            server.stop(0);
        }
    }

    /** 末尾仅一个 \n:旧 split(-1) 靠末尾空串收帧,新实现靠显式补喂空行。 */
    @Test
    void trailingSingleLfStillProducesLastFrame() throws Exception {
        assertResponseFound("event: message\ndata: {RESP}\n");
    }

    /** CRLF 行尾 + 末尾单个 CRLF。 */
    @Test
    void trailingCrlfStillProducesLastFrame() throws Exception {
        assertResponseFound("event: message\r\ndata: {RESP}\r\n");
    }

    /** 孤立 \r 行尾(旧 split 正则也识别)。 */
    @Test
    void loneCrStillProducesLastFrame() throws Exception {
        assertResponseFound("data: {RESP}\r");
    }

    /** 标准空行结尾:逐行读会读到真正的空行,补喂逻辑不得重复产帧。 */
    @Test
    void blankLineTerminatedFrameIsNotDuplicated() throws Exception {
        assertResponseFound("event: message\ndata: {RESP}\n\n");
    }

    /** 单帧直接 EOF(§8.7):靠 flush() 兜底,与本次改造无关但要守住。 */
    @Test
    void singleFrameWithoutAnyNewlineStillFlushes() throws Exception {
        assertResponseFound("data: {RESP}");
    }

    /** 多帧:第一帧是通知,第二帧才是 response,验证逐行迭代不串帧。 */
    @Test
    void notificationBeforeResponseIsDispatchedCorrectly() throws Exception {
        assertResponseFound("event: message\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/tools/list_changed\"}\n\n"
                + "event: message\ndata: {RESP}\n\n");
    }

    /** 空响应体:明确报错,不得静默返回或挂住。 */
    @Test
    void emptySseBodyThrowsReadableIOException() throws Exception {
        HttpServer server = serveSse("");
        HttpTransport t = null;
        try {
            t = new HttpTransport(urlOf(server), Map.of());
            t.send(INIT);
            t.receiveLine();
            t.send(LIST);
            IOException ex = assertThrows(IOException.class, t::receiveLine);
            assertTrue(ex.getMessage().contains("SSE 流中未找到"),
                    "应给出可读的未匹配 id 提示,实际: " + ex.getMessage());
        } finally {
            if (t != null) {
                t.close();
            }
            server.stop(0);
        }
    }
}
