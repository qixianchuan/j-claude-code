package dev.jclaudecode.llm;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import dev.jclaudecode.model.ContentBlock;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Provider 测试接缝回环测试(notes/33 D1/D2):
 * 利用包私有构造器注入本地 HttpServer 地址与 HttpClient,
 * 验证"接缝真的能连上测试端点"——生产默认走 API_URL,测试可指向 localhost。
 */
class ProviderSeamTest {

    private static HttpServer server;

    @BeforeAll
    static void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/messages", ProviderSeamTest::anthropicHandle);
        server.createContext("/v1/chat/completions", ProviderSeamTest::openaiHandle);
        server.start();
    }

    @AfterAll
    static void stopServer() {
        if (server != null) server.stop(0);
    }

    /** Anthropic SSE 流:content_block_start/delta/stop + message_delta(stop_reason) + message_stop。 */
    private static void anthropicHandle(HttpExchange ex) throws IOException {
        String sse = "data: {\"type\":\"message_start\",\"message\":{\"id\":\"m1\",\"model\":\"test\"}}\n\n"
                + "data: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"text\",\"text\":\"\"}}\n\n"
                + "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"接缝通了\"}}\n\n"
                + "data: {\"type\":\"content_block_stop\",\"index\":0}\n\n"
                + "data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"}}\n\n"
                + "data: {\"type\":\"message_stop\"}\n\n";
        byte[] b = sse.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/event-stream");
        ex.sendResponseHeaders(200, b.length);
        ex.getResponseBody().write(b);
        ex.close();
    }

    private static String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/messages";
    }

    private static HttpClient testClient() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    @Test
    void anthropicSeamRoundTrips() throws Exception {
        AnthropicProvider provider = new AnthropicProvider(
                URI.create(baseUrl()), testClient(), "test-key", "test-model");
        var request = new TurnRequest("hi", List.of(), List.of(), 100);
        var turn = provider.stream(request, null);
        assertNotNull(turn);
        assertFalse(turn.blocks().isEmpty(), "接缝应能拿到假服务器的响应");
        var first = turn.blocks().get(0);
        assertTrue(first instanceof ContentBlock.Text, "首块应为文本:" + first);
        assertTrue(((ContentBlock.Text) first).text().contains("接缝通了"),
                "文本内容应来自本地假服务器:" + first);
    }

    @Test
    void openaiSeamRoundTrips() throws Exception {
        // OpenAI 兼容端点根地址为 /v1;/v1/chat/completions 已在 @BeforeAll 注册
        String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
        OpenAICompatProvider provider = new OpenAICompatProvider("test-key", base, "test-model", testClient());
        var request = new TurnRequest("hi", List.of(), List.of(), 100);
        var turn = provider.stream(request, null);
        assertNotNull(turn);
        assertFalse(turn.blocks().isEmpty(), "OpenAI 接缝应能拿到假服务器响应");
    }

    private static void openaiHandle(HttpExchange ex) throws IOException {
        String response = "data: {\"id\":\"c1\",\"choices\":[{\"delta\":{\"content\":\"好\"},"
                + "\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n";
        byte[] b = response.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/event-stream");
        ex.sendResponseHeaders(200, b.length);
        ex.getResponseBody().write(b);
        ex.close();
    }
}
