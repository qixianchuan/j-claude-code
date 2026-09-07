package dev.jclaudecode.llm;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.jclaudecode.model.ContentBlock;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * OpenAICompatProvider 流解析与错误路径测试(notes/33,llm 覆盖率):
 * 覆盖 chat/completions SSE 解析、非 2xx、坏帧跳过、工具调用碎片累积。
 */
class OpenAICompatProviderTest {

    private static HttpServer server;
    private static String baseUrl;

    @BeforeAll
    static void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", OpenAICompatProviderTest::handle);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
    }

    @AfterAll
    static void stopServer() {
        if (server != null) server.stop(0);
    }

    /** 按 key 路由:tool-key → 工具调用流;ok-key → 正常文本流;其它 → 401。 */
    private static void handle(HttpExchange ex) throws IOException {
        String key = ex.getRequestHeaders().getFirst("Authorization");
        if ("Bearer tool-key".equals(key)) {
            sse(ex, "data: {\"id\":\"c1\",\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"t1\","
                    + "\"function\":{\"name\":\"read\",\"arguments\":\"{\\\"path\\\":\\\"\"}}]},\"finish_reason\":null}]}\n\n"
                    + "data: {\"id\":\"c2\",\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,"
                    + "\"function\":{\"arguments\":\"a.txt\\\"}\"}}]},\"finish_reason\":\"tool_calls\"}]}\n\n"
                    + "data: [DONE]\n\n");
            return;
        }
        if (!"Bearer ok-key".equals(key)) {
            json(ex, 401, "{\"error\":{\"message\":\"bad key\"}}");
            return;
        }
        sse(ex, "data: {\"id\":\"c1\",\"choices\":[{\"delta\":{\"content\":\"回答\"},\"finish_reason\":null}]}\n\n"
                + "data: {\"id\":\"c2\",\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n"
                + "data: not-json\n\n" // 坏帧应被跳过
                + "data: [DONE]\n\n");
    }

    private static void sse(HttpExchange ex, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/event-stream");
        ex.sendResponseHeaders(200, b.length);
        ex.getResponseBody().write(b);
        ex.close();
    }

    private static void json(HttpExchange ex, int status, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(status, b.length);
        ex.getResponseBody().write(b);
        ex.close();
    }

    private OpenAICompatProvider provider() {
        return new OpenAICompatProvider("ok-key", baseUrl, "test-model",
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
    }

    private TurnRequest req() {
        return new TurnRequest("hi", List.of(), List.of(), 100);
    }

    @Test
    void streamParsesTextAndSkipsBadFrames() throws Exception {
        var turn = provider().stream(req(), null);
        assertNotNull(turn);
        assertEquals("end_turn", turn.stopReason(), "finish_reason stop → end_turn");
        assertFalse(turn.blocks().isEmpty());
        var first = turn.blocks().get(0);
        assertTrue(first instanceof ContentBlock.Text);
        assertEquals("回答", ((ContentBlock.Text) first).text());
    }

    @Test
    void toolCallsAccumulateAcrossFrames() throws Exception {
        var turn = new OpenAICompatProvider("tool-key", baseUrl, "test-model",
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build())
                .stream(req(), null);
        assertNotNull(turn);
        assertEquals("tool_use", turn.stopReason());
        assertFalse(turn.blocks().isEmpty());
        var block = turn.blocks().stream()
                .filter(b -> b instanceof ContentBlock.ToolUse)
                .findFirst().orElseThrow();
        ContentBlock.ToolUse tu = (ContentBlock.ToolUse) block;
        assertEquals("read", tu.name());
        assertEquals("a.txt", tu.input().path("path").asText(),
                "arguments 碎片应拼成完整 JSON");
    }

    @Test
    void non2xxThrowsHttpStatusException() {
        HttpStatusException ex = assertThrows(HttpStatusException.class,
                () -> new OpenAICompatProvider("bad-key", baseUrl, "test-model",
                        HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build())
                        .stream(req(), null));
        assertEquals(401, ex.statusCode());
    }
}
