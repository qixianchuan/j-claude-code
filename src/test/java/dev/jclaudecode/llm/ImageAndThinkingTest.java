package dev.jclaudecode.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;
import dev.jclaudecode.model.Role;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 图片序列化与 Anthropic thinking 预算(notes/385 / notes/386,阶段十一 G73/G75)。
 *
 * <p>两个 Provider 各有一套线格式,这里逐条钉住:Anthropic 直通 image 块、
 * OpenAI 必须把用户消息转成 content parts(image_url data URI);
 * 同时钉住"没配强度就不发 thinking"这条反向断言——否则等于给所有既有用户
 * 默认改了请求体。
 */
class ImageAndThinkingTest {

    private static HttpServer server;
    private static String baseUrl;
    private static final AtomicReference<String> LAST_BODY = new AtomicReference<>();

    @BeforeAll
    static void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/messages", ex -> handle(ex, true));
        server.createContext("/v1/chat/completions", ex -> handle(ex, false));
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
    }

    @AfterAll
    static void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @AfterEach
    void reset() {
        LAST_BODY.set(null);
        ModelDialect.setSessionEffort(null);
    }

    private static void handle(HttpExchange ex, boolean anthropic) throws IOException {
        LAST_BODY.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        String body = anthropic
                ? "event: message_start\ndata: {\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":1}}}\n\n"
                        + "event: content_block_start\ndata: {\"type\":\"content_block_start\",\"index\":0,"
                        + "\"content_block\":{\"type\":\"text\",\"text\":\"\"}}\n\n"
                        + "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":0,"
                        + "\"delta\":{\"type\":\"text_delta\",\"text\":\"ok\"}}\n\n"
                        + "event: content_block_stop\ndata: {\"type\":\"content_block_stop\",\"index\":0}\n\n"
                        + "event: message_delta\ndata: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"},"
                        + "\"usage\":{\"output_tokens\":1}}\n\n"
                        + "event: message_stop\ndata: {\"type\":\"message_stop\"}\n\n"
                : "data: {\"id\":\"c1\",\"choices\":[{\"delta\":{\"content\":\"ok\"},\"finish_reason\":null}]}\n\n"
                        + "data: {\"id\":\"c2\",\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n"
                        + "data: [DONE]\n\n";
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        // R491:两条分支的响应体都是 SSE 帧,此前 OpenAI 分支却声明 application/json ——
        // 夹具自身不一致(当时无人校验该头,所以一直没暴露)。生产侧现已校验 Content-Type
        // (审查 §2.13),按事实统一为 text/event-stream。
        ex.getResponseHeaders().set("Content-Type", "text/event-stream");
        ex.sendResponseHeaders(200, bytes.length);
        try (var os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static JsonNode lastBody() throws Exception {
        return new ObjectMapper().readTree(LAST_BODY.get());
    }

    private static HttpClient client() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    private static Message userWithImage() {
        return new Message(Role.USER, List.of(
                new ContentBlock.Text("看图"),
                new ContentBlock.Image("image/png", "QUJD", "shot.png")));
    }

    private static TurnRequest request() {
        return new TurnRequest(null, List.of(userWithImage()), List.of(), 512);
    }

    // ---------- 图片 ----------

    @Test
    void anthropicPassesImageBlockThroughVerbatim() throws Exception {
        AnthropicProvider p = new AnthropicProvider(URI.create(baseUrl + "/messages"), client(),
                "k", "claude-sonnet-4-6", false);

        p.stream(request(), null);

        JsonNode content = lastBody().path("messages").get(0).path("content");
        JsonNode image = content.get(1);
        assertEquals("image", image.path("type").asText());
        assertEquals("base64", image.path("source").path("type").asText());
        assertEquals("image/png", image.path("source").path("media_type").asText());
        assertEquals("QUJD", image.path("source").path("data").asText());
    }

    @Test
    void openaiConvertsUserMessageToContentParts() throws Exception {
        OpenAICompatProvider p = OpenAICompatProvider.create("k", baseUrl, "gpt-4o-mini");

        p.stream(request(), null);

        JsonNode content = lastBody().path("messages").get(0).path("content");
        assertTrue(content.isArray(), "带图时 content 必须是 parts 数组: " + content);
        assertEquals("text", content.get(0).path("type").asText());
        assertEquals("看图", content.get(0).path("text").asText());
        assertEquals("image_url", content.get(1).path("type").asText());
        assertTrue(content.get(1).path("image_url").path("url").asText()
                .startsWith("data:image/png;base64,QUJD"),
                "必须是 data URI: " + content.get(1).path("image_url").path("url").asText());
    }

    @Test
    void openaiKeepsPlainStringWhenNoImage() throws Exception {
        // 反向断言:没有图片时请求体形态与改造前逐字一致(不用 parts 数组)
        OpenAICompatProvider p = OpenAICompatProvider.create("k", baseUrl, "gpt-4o-mini");

        p.stream(new TurnRequest(null, List.of(Message.userText("纯文本")), List.of(), 512), null);

        JsonNode content = lastBody().path("messages").get(0).path("content");
        assertTrue(content.isTextual(), "无图片时保持单字符串: " + content);
        assertEquals("纯文本", content.asText());
    }

    // ---------- Anthropic thinking ----------

    @Test
    void anthropicSendsThinkingBudgetWhenEffortSet() throws Exception {
        ModelDialect.setSessionEffort("high");
        AnthropicProvider p = new AnthropicProvider(URI.create(baseUrl + "/messages"), client(),
                "k", "claude-sonnet-4-6", false);

        p.stream(new TurnRequest(null, List.of(Message.userText("hi")), List.of(), 512), null);

        JsonNode body = lastBody();
        assertEquals("enabled", body.path("thinking").path("type").asText());
        assertEquals(32768, body.path("thinking").path("budget_tokens").asInt(), "high 映射 32k");
        assertTrue(body.path("max_tokens").asInt() > 32768,
                "官方要求 budget_tokens < max_tokens,上限必须被抬高: " + body.path("max_tokens"));
    }

    @Test
    void anthropicOmitsThinkingWithoutEffort() throws Exception {
        // 反向断言:没配强度就完全不发 thinking(既有用户请求体零变化)
        AnthropicProvider p = new AnthropicProvider(URI.create(baseUrl + "/messages"), client(),
                "k", "claude-sonnet-4-6", false);

        p.stream(new TurnRequest(null, List.of(Message.userText("hi")), List.of(), 512), null);

        JsonNode body = lastBody();
        assertTrue(body.path("thinking").isMissingNode(), "未配强度不得发送 thinking");
        assertEquals(512, body.path("max_tokens").asInt(), "max_tokens 保持请求原值");
    }

    @Test
    void nonClaudeModelNeverGetsThinking() {
        // 能力判断是启发式(不联网拉元数据),非 Claude 家族一律不发
        assertFalse(ModelDialect.supportsAnthropicThinking("gpt-4o-mini"));
        assertFalse(ModelDialect.supportsAnthropicThinking("claude-3-5-sonnet"));
        assertTrue(ModelDialect.supportsAnthropicThinking("claude-sonnet-4-6"));
    }
}
