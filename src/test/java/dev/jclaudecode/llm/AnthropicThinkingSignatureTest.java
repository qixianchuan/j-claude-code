package dev.jclaudecode.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;
import dev.jclaudecode.model.Role;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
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
 * 扩展思考块的 `signature` 回传契约（R543 批次 C 的 P0-1）。
 *
 * <p><b>为什么单独立类</b>：官方对 Anthropic 扩展思考的硬契约是"signature 是加密后的完整推理，
 * 多轮与 tool-use 回传时必须原样带回"。本仓此前把 {@code signature_delta} 落到 {@code default}
 * 分支静默丢弃，全仓测试里 {@code signature} 关键字 <b>0 命中</b> —— 也就是说，把累积逻辑整段删掉
 * 都不会有用例变红。后果不是报错而是"看起来能用"：同会话第二轮起请求里的 thinking 块缺 signature，
 * Anthropic 返回 {@code 400 invalid_request_error: Invalid signature in thinking block}，而 400
 * 不在 {@link WithRetry} 的可重试集合内 —— 该会话内彻底不可用。
 *
 * <p>夹具手法沿用 {@link ImageAndThinkingTest}（本地 SSE 端点 + LAST_BODY 抓请求体），
 * 因为 {@code BlockBuilder} 是 AnthropicProvider 的私有内部类，只能走包私有构造器。
 */
class AnthropicThinkingSignatureTest {

    private static HttpServer server;
    private static String baseUrl;
    private static final AtomicReference<String> LAST_BODY = new AtomicReference<>();

    /** 第一轮响应：thinking 块 + thinking_delta + signature_delta（官方每个 thinking 块末尾必发）。 */
    private static final String THINKING_STREAM = ""
            + "event: message_start\ndata: {\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":1}}}\n\n"
            + "event: content_block_start\ndata: {\"type\":\"content_block_start\",\"index\":0,"
            + "\"content_block\":{\"type\":\"thinking\",\"thinking\":\"\"}}\n\n"
            + "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":0,"
            + "\"delta\":{\"type\":\"thinking_delta\",\"thinking\":\"先想\"}}\n\n"
            + "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":0,"
            + "\"delta\":{\"type\":\"signature_delta\",\"signature\":\"SIGN-abc+=\"}}\n\n"
            + "event: content_block_stop\ndata: {\"type\":\"content_block_stop\",\"index\":0}\n\n"
            + "event: message_delta\ndata: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"},"
            + "\"usage\":{\"output_tokens\":1}}\n\n"
            + "event: message_stop\ndata: {\"type\":\"message_stop\"}\n\n";

    /** 第一轮响应（redacted_thinking 形态）：data 是不透明密文，官方同样要求原样回传。 */
    private static final String REDACTED_STREAM = ""
            + "event: message_start\ndata: {\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":1}}}\n\n"
            + "event: content_block_start\ndata: {\"type\":\"content_block_start\",\"index\":0,"
            + "\"content_block\":{\"type\":\"redacted_thinking\",\"data\":\"OPAQUE-CIPHER\"}}\n\n"
            + "event: content_block_stop\ndata: {\"type\":\"content_block_stop\",\"index\":0}\n\n"
            + "event: message_delta\ndata: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"},"
            + "\"usage\":{\"output_tokens\":1}}\n\n"
            + "event: message_stop\ndata: {\"type\":\"message_stop\"}\n\n";

    private static volatile String nextStream = THINKING_STREAM;

    @BeforeAll
    static void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/messages", AnthropicThinkingSignatureTest::handle);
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
        nextStream = THINKING_STREAM;
    }

    private static void handle(HttpExchange ex) throws IOException {
        LAST_BODY.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        byte[] bytes = nextStream.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/event-stream");
        ex.sendResponseHeaders(200, bytes.length);
        try (var os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static JsonNode lastBody() throws Exception {
        return new ObjectMapper().readTree(LAST_BODY.get());
    }

    private static AnthropicProvider provider() {
        return new AnthropicProvider(URI.create(baseUrl + "/messages"),
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build(),
                "k", "claude-sonnet-4-6", false);
    }

    /** 第二轮请求：把第一轮的 assistant  blocks 原样作为历史喂回去（正是缺陷触发点）。 */
    private static TurnRequest followUp(List<ContentBlock> previousBlocks) {
        return new TurnRequest(null,
                List.of(Message.userText("继续"), Message.assistant(previousBlocks)),
                List.of(), 512);
    }

    @Test
    void signatureDeltaIsAccumulatedIntoThinkingBlock() throws Exception {
        var turn = provider().stream(new TurnRequest(null,
                List.of(Message.userText("第一问")), List.of(), 512), null);

        ContentBlock.Thinking thinking = turn.blocks().stream()
                .filter(b -> b instanceof ContentBlock.Thinking)
                .map(b -> (ContentBlock.Thinking) b)
                .findFirst()
                .orElseThrow(() -> new AssertionError("应产出 Thinking 块: " + turn.blocks()));
        assertEquals("先想", thinking.thinking());
        // 反向断言：删掉 applyDelta 里的 signature_delta 分支，这一条立刻红
        assertEquals("SIGN-abc+=", thinking.signature(),
                "signature_delta 必须累积进 Thinking 块，否则回传时 400 且不可重试（P0-1）");
    }

    @Test
    void secondRoundSendsThinkingBlockBackWithSignature() throws Exception {
        var first = provider().stream(new TurnRequest(null,
                List.of(Message.userText("第一问")), List.of(), 512), null);

        provider().stream(followUp(first.blocks()), null);

        JsonNode history = lastBody().path("messages");
        JsonNode thinkingNode = null;
        for (JsonNode message : history) {
            for (JsonNode block : message.path("content")) {
                if ("thinking".equals(block.path("type").asText())) {
                    thinkingNode = block;
                }
            }
        }
        assertTrue(thinkingNode != null, "历史里应带 thinking 块: " + LAST_BODY.get());
        assertTrue(thinkingNode.hasNonNull("signature") && !thinkingNode.path("signature").asText().isEmpty(),
                "回传给 Anthropic 的 thinking 块必须带 signature —— 缺失即 400 Invalid signature（P0-1）");
        assertEquals("SIGN-abc+=", thinkingNode.path("signature").asText());
    }

    @Test
    void redactedThinkingSurvivesAndIsSentBackVerbatim() throws Exception {
        nextStream = REDACTED_STREAM;
        var first = provider().stream(new TurnRequest(null,
                List.of(Message.userText("第一问")), List.of(), 512), null);

        ContentBlock.Redacted redacted = first.blocks().stream()
                .filter(b -> b instanceof ContentBlock.Redacted)
                .map(b -> (ContentBlock.Redacted) b)
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "redacted_thinking 曾落到 default -> null 被整块丢弃（P0-1 同契约）: " + first.blocks()));
        assertEquals("OPAQUE-CIPHER", redacted.data());

        provider().stream(followUp(first.blocks()), null);
        JsonNode sent = lastBody().path("messages").get(1).path("content").get(0);
        assertEquals("redacted_thinking", sent.path("type").asText());
        assertEquals("OPAQUE-CIPHER", sent.path("data").asText(), "密文必须原样带回");
    }

    @Test
    void absentSignatureIsNotWrittenAsEmptyString() {
        // 写空串会被服务端当成"被篡改的思考块"拒绝，比缺失更糟；旧存档/非 Anthropic 源走这条路
        assertFalse(new ContentBlock.Thinking("先想", null).toJsonNode().has("signature"),
                "无签名时不得写 signature 字段");
        assertFalse(new ContentBlock.Thinking("先想", "").toJsonNode().has("signature"));
        assertEquals("先想", new ContentBlock.Thinking("先想").thinking(), "单参兼容构造仍在");
    }
}
