package dev.jclaudecode.llm;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.jclaudecode.model.ContentBlock;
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

import static org.junit.jupiter.api.Assertions.*;

/**
 * AnthropicProvider 流解析与错误路径测试(notes/33,llm 覆盖率主力):
 * 用包私有接缝注入本地 HttpServer,覆盖 SSE 各帧分支、非 2xx、SSE error 帧、网络错误。
 */
class AnthropicProviderTest {

    private static HttpServer server;
    private static String baseUrl;

    @BeforeAll
    static void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/messages", AnthropicProviderTest::handle);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/messages";
    }

    @AfterAll
    static void stopServer() {
        if (server != null) server.stop(0);
    }

    /** 每个测试后恢复默认 /messages handler(sseReroute 会换掉它,防污染后续测试)。 */
    @AfterEach
    void restoreDefaultHandler() throws IOException {
        server.removeContext("/messages");
        server.createContext("/messages", AnthropicProviderTest::handle);
    }

    /** 按 x-api-key 路由:ok-key → 正常流;err-key → SSE error 帧;其它 → 401。 */
    private static void handle(HttpExchange ex) throws IOException {
        String key = ex.getRequestHeaders().getFirst("x-api-key");
        if ("err-key".equals(key)) {
            sse(ex, 200, "data: {\"type\":\"error\",\"error\":{\"type\":\"overloaded_error\",\"message\":\"busy\"}}\n\n");
            return;
        }
        if (!"ok-key".equals(key)) {
            json(ex, 401, "{\"type\":\"error\",\"error\":{\"type\":\"authentication_error\",\"message\":\"no key\"}}");
            return;
        }
        sse(ex, 200, "data: {\"type\":\"message_start\",\"message\":{\"id\":\"m\",\"model\":\"t\"}}\n\n"
                + "data: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"text\",\"text\":\"\"}}\n\n"
                + "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"你好\"}}\n\n"
                + "data: {\"type\":\"content_block_stop\",\"index\":0}\n\n"
                + "data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"}}\n\n"
                + "data: {\"type\":\"message_stop\"}\n\n");
    }

    private static void sse(HttpExchange ex, int status, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/event-stream");
        ex.sendResponseHeaders(status, b.length);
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

    private AnthropicProvider provider(String key) {
        return new AnthropicProvider(URI.create(baseUrl),
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build(),
                key, "test-model");
    }

    private TurnRequest req() {
        return new TurnRequest("hi", List.of(), List.of(), 100);
    }

    @Test
    void streamParsesSseAndReturnsTextBlock() throws Exception {
        var turn = provider("ok-key").stream(req(), null);
        assertNotNull(turn);
        assertEquals("end_turn", turn.stopReason());
        assertFalse(turn.blocks().isEmpty());
        var first = turn.blocks().get(0);
        assertTrue(first instanceof ContentBlock.Text);
        assertEquals("你好", ((ContentBlock.Text) first).text());
    }

    @Test
    void streamPassesTextDeltasToListener() throws Exception {
        StringBuilder seen = new StringBuilder();
        var turn = provider("ok-key").stream(req(), text -> seen.append(text));
        assertEquals("你好", seen.toString());
        assertNotNull(turn);
    }

    @Test
    void non2xxThrowsHttpStatusException() {
        HttpStatusException ex = assertThrows(HttpStatusException.class,
                () -> provider("bad-key").stream(req(), null));
        assertEquals(401, ex.statusCode());
        assertTrue(ex.body().contains("authentication_error"));
    }

    @Test
    void sseErrorFrameWithoutBlocksThrows() {
        IOException ex = assertThrows(IOException.class,
                () -> provider("err-key").stream(req(), null));
        assertTrue(ex.getMessage().contains("overloaded_error"),
                "SSE error 帧应透出类型,消息:" + ex.getMessage());
    }

    @Test
    void sseErrorStateDoesNotLeakAcrossStreams() throws Exception {
        // 复现实测缺陷(实例字段跨调用残留):同一个 provider 实例连续两次 stream。
        // 第一次流:error 帧 + 有效内容块 —— 有块不抛异常,但旧实现把 error 类型存进了实例字段。
        var p = provider("ok-key");
        sseReroute(ex -> sse(ex, 200,
                "data: {\"type\":\"error\",\"error\":{\"type\":\"overloaded_error\",\"message\":\"busy\"}}\n\n"
                + "data: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"text\",\"text\":\"hi\"}}\n\n"
                + "data: {\"type\":\"content_block_stop\",\"index\":0}\n\n"
                + "data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"}}\n\n"));
        var first = p.stream(req(), null);
        assertFalse(first.blocks().isEmpty(), "第一次流有内容块,不应抛异常");

        // 第二次流:正常但内容为空。旧实现因残留的 sseErrorType 会误报
        // IOException("[overloaded_error] ...");修复后(SSE 状态为局部变量)应正常返回空轮。
        // R491:补上 message_stop —— "合法的空答复"也必须正常收尾。缺终止哨兵的流现在
        // 会按截断报错(审查 §2.13),那是另一个关注点,不该混进本用例的观察面。
        sseReroute(ex -> sse(ex, 200,
                "data: {\"type\":\"message_start\",\"message\":{\"id\":\"m\",\"model\":\"t\"}}\n\n"
                        + "data: {\"type\":\"message_stop\"}\n\n"));
        var second = p.stream(req(), null);
        assertNotNull(second, "空流不应因上一轮的 error 帧残留状态误报");
        assertTrue(second.blocks().isEmpty(), "空流应产出零内容块");
    }

    @Test
    void malformedSseFramesAreSkipped() throws Exception {
        // 坏 JSON 帧被跳过,流仍正常结束(不抛异常)
        sseReroute(ex -> sse(ex, 200, "data: not-json\n\n"
                + "data: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"text\",\"text\":\"\"}}\n\n"
                + "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"a\"}}\n\n"
                + "data: {\"type\":\"content_block_stop\",\"index\":0}\n\n"
                + "data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"}}\n\n"
                + "data: {\"type\":\"message_stop\"}\n\n"));
        var turn = provider("ok-key").stream(req(), null);
        assertNotNull(turn);
        assertFalse(turn.blocks().isEmpty(), "坏帧后正常帧仍应解析出块");
    }

    @Test
    void endpointForResolvesBaseUrls() {
        // null/空白 → 官方端点
        assertEquals(URI.create("https://api.anthropic.com/v1/messages"), AnthropicProvider.endpointFor(null));
        assertEquals(URI.create("https://api.anthropic.com/v1/messages"), AnthropicProvider.endpointFor("  "));
        // 主机根 → 补 /v1/messages
        assertEquals(URI.create("https://gw.example.com/v1/messages"),
                AnthropicProvider.endpointFor("https://gw.example.com"));
        // 已含 /v1 → 只补 /messages
        assertEquals(URI.create("https://gw.example.com/v1/messages"),
                AnthropicProvider.endpointFor("https://gw.example.com/v1"));
        // 完整端点 → 原样;尾斜杠先剥
        assertEquals(URI.create("https://gw.example.com/v1/messages"),
                AnthropicProvider.endpointFor("https://gw.example.com/v1/messages"));
        assertEquals(URI.create("https://gw.example.com/v1/messages"),
                AnthropicProvider.endpointFor("https://gw.example.com///"));
    }

    @FunctionalInterface
    private interface Handler {
        void accept(HttpExchange ex) throws IOException;
    }

    /** 临时把 /messages 处理器换成指定桩,测完恢复默认。 */
    private void sseReroute(Handler h) throws IOException {
        server.removeContext("/messages");
        server.createContext("/messages", h::accept);
    }

    // ---- 提示词缓存(notes/364,阶段十 G53)----

    /** 返回正常 SSE,同时把请求体原样存进框里供断言。 */
    private void captureBody(java.util.concurrent.atomic.AtomicReference<String> box) throws IOException {
        sseReroute(ex -> {
            box.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            sse(ex, 200, "data: {\"type\":\"message_start\",\"message\":{\"id\":\"m\",\"model\":\"t\"}}\n\n"
                    + "data: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"text\",\"text\":\"\"}}\n\n"
                    + "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"ok\"}}\n\n"
                    + "data: {\"type\":\"content_block_stop\",\"index\":0}\n\n"
                    + "data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"}}\n\n"
                    + "data: {\"type\":\"message_stop\"}\n\n");
        });
    }

    @Test
    void promptCacheOffKeepsRequestShapeUnchanged() throws Exception {
        var box = new java.util.concurrent.atomic.AtomicReference<String>();
        captureBody(box);
        AnthropicProvider p = new AnthropicProvider(URI.create(baseUrl),
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build(),
                "ok-key", "test-model", false);
        p.stream(new TurnRequest("sys", List.of(dev.jclaudecode.model.Message.userText("hi")),
                List.of(), 100), null);

        com.fasterxml.jackson.databind.JsonNode body =
                new com.fasterxml.jackson.databind.ObjectMapper().readTree(box.get());
        assertTrue(body.path("system").isTextual(), "关缓存时 system 必须保持字符串形态(与改造前逐字一致)");
        assertTrue(body.path("messages").get(0).path("content").get(0).path("cache_control").isMissingNode());
    }

    @Test
    void promptCacheAddsBreakpointsToSystemToolsAndLastMessage() throws Exception {
        var box = new java.util.concurrent.atomic.AtomicReference<String>();
        captureBody(box);
        AnthropicProvider p = new AnthropicProvider(URI.create(baseUrl),
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build(),
                "ok-key", "test-model", true);
        var specs = List.of(new dev.jclaudecode.tool.ToolSpec("A", "a",
                com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode()
                        .put("type", "object"), true, false),
                new dev.jclaudecode.tool.ToolSpec("B", "b",
                        com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode()
                                .put("type", "object"), true, false));
        p.stream(new TurnRequest("sys", List.of(dev.jclaudecode.model.Message.userText("hi")),
                specs, 100), null);

        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        com.fasterxml.jackson.databind.JsonNode body = mapper.readTree(box.get());
        // 断点①:system 升级为单块数组并挂 cache_control
        assertTrue(body.path("system").isArray());
        assertEquals("ephemeral", body.path("system").get(0).path("cache_control").path("type").asText());
        // 断点②:最后一个 tool 定义
        assertEquals("ephemeral", body.path("tools").get(1).path("cache_control").path("type").asText());
        assertEquals("A", body.path("tools").get(0).path("name").asText(), "断点只挂最后一个 tool");
        // 断点③:最后一条消息的最后一个内容块
        com.fasterxml.jackson.databind.JsonNode content = body.path("messages").get(0).path("content");
        assertEquals("ephemeral", content.get(content.size() - 1).path("cache_control").path("type").asText());
    }

    @Test
    void cacheUsageFieldsAreParsed() throws Exception {
        sseReroute(ex -> sse(ex, 200,
                "data: {\"type\":\"message_start\",\"message\":{\"id\":\"m\",\"model\":\"t\","
                        + "\"usage\":{\"input_tokens\":10,\"cache_read_input_tokens\":500,"
                        + "\"cache_creation_input_tokens\":100}}}\n\n"
                + "data: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"text\",\"text\":\"\"}}\n\n"
                + "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"ok\"}}\n\n"
                + "data: {\"type\":\"content_block_stop\",\"index\":0}\n\n"
                + "data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"},"
                + "\"usage\":{\"output_tokens\":7}}\n\n"
                + "data: {\"type\":\"message_stop\"}\n\n"));
        var turn = provider("ok-key").stream(req(), null);
        assertEquals(10, turn.usage().inputTokens());
        assertEquals(7, turn.usage().outputTokens());
        assertEquals(500, turn.usage().cacheReadTokens(), "cache_read 必须被解析");
        assertEquals(100, turn.usage().cacheCreationTokens(), "cache_creation 必须被解析");
        assertTrue(turn.usage().hasCacheInfo());
    }
}
