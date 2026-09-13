package dev.jclaudecode.llm;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 流未正常结束的判定测试(审查 §2.13,round 491)。
 *
 * <p><b>守的是什么</b>:读循环拿到 EOF 时,若<b>既没有终止哨兵</b>(Anthropic 的
 * {@code message_stop} / OpenAI 兼容的 {@code [DONE]})<b>、又没有内容、又没有停因</b>,
 * 那说明流被截断或网关返回了非 SSE 响应 —— 此时<b>必须抛错</b>,
 * 而不是像此前那样被上层当成"模型回了空答复"静默落盘结束本轮。
 *
 * <p><b>反向断言同样重要</b>:合法的正常流、以及"截断但已有部分文本"的流
 * 都<b>不能</b>被误判成故障 —— 否则这个防护会变成新的假警报源。
 * 故本类同时钉住四个正例(正常 / 有部分内容 / Content-Type 缺失)。
 */
class StreamIncompleteTest {

    private static HttpServer server;
    private static String base;
    private static HttpClient http;

    @BeforeAll
    static void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());

        // 截断:只有 message_start,没有 message_stop,也没有任何内容
        server.createContext("/anthropic/truncated", ex -> sse(ex, 200,
                "data: {\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":7}}}\n\n"));

        // 网关/代理拦截页:200 + text/html
        server.createContext("/anthropic/html", ex -> html(ex,
                "<html><body>Please sign in to the corporate proxy</body></html>"));

        // 正常流:有内容 + message_stop
        server.createContext("/anthropic/ok", ex -> sse(ex, 200,
                "data: {\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":7}}}\n\n"
                        + "data: {\"type\":\"content_block_start\",\"index\":0,"
                        + "\"content_block\":{\"type\":\"text\",\"text\":\"\"}}\n\n"
                        + "data: {\"type\":\"content_block_delta\",\"index\":0,"
                        + "\"delta\":{\"type\":\"text_delta\",\"text\":\"你好\"}}\n\n"
                        + "data: {\"type\":\"content_block_stop\",\"index\":0}\n\n"
                        + "data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"}}\n\n"
                        + "data: {\"type\":\"message_stop\"}\n\n"));

        // 截断但已有部分文本:没有 message_stop,但内容非空 → 必须照常返回部分文本
        server.createContext("/anthropic/partial", ex -> sse(ex, 200,
                "data: {\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":7}}}\n\n"
                        + "data: {\"type\":\"content_block_start\",\"index\":0,"
                        + "\"content_block\":{\"type\":\"text\",\"text\":\"\"}}\n\n"
                        + "data: {\"type\":\"content_block_delta\",\"index\":0,"
                        + "\"delta\":{\"type\":\"text_delta\",\"text\":\"半截\"}}\n\n"));

        // OpenAI 兼容侧:按路径后缀分派(provider 会在 baseUrl 后拼 /chat/completions)
        server.createContext("/openai", StreamIncompleteTest::handleOpenAi);

        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
        http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    @AfterAll
    static void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    /** OpenAI 兼容侧:路径含 trunc → 无 [DONE] 无内容;含 html → 拦截页;否则正常流。 */
    private static void handleOpenAi(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        if (path.contains("trunc")) {
            // 有帧、但既无内容也无 finish_reason、更没有 [DONE] —— 典型的中途断流
            sse(ex, 200, "data: {\"id\":\"c1\",\"choices\":[{\"delta\":{},\"finish_reason\":null}]}\n\n");
            return;
        }
        if (path.contains("html")) {
            html(ex, "<html><body>Proxy login</body></html>");
            return;
        }
        sse(ex, 200, "data: {\"id\":\"c1\",\"choices\":[{\"delta\":{\"content\":\"回答\"},\"finish_reason\":null}]}\n\n"
                + "data: {\"id\":\"c2\",\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n"
                + "data: [DONE]\n\n");
    }

    private static void sse(HttpExchange ex, int status, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/event-stream");
        ex.sendResponseHeaders(status, b.length);
        ex.getResponseBody().write(b);
        ex.close();
    }

    private static void html(HttpExchange ex, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
        ex.sendResponseHeaders(200, b.length);
        ex.getResponseBody().write(b);
        ex.close();
    }

    private AnthropicProvider anthropic(String path) {
        return new AnthropicProvider(URI.create(base + path), http, "test-key", "test-model");
    }

    private OpenAICompatProvider openai(String suffix) {
        return new OpenAICompatProvider("test-key", base + "/openai/" + suffix, "test-model", http);
    }

    private static TurnRequest req() {
        return new TurnRequest("hi", List.of(), List.of(), 100);
    }

    /** 截断流:没有终止哨兵、没有内容、没有停因 → 必须抛 StreamIncompleteException。 */
    @Test
    void truncatedAnthropicStreamThrowsInsteadOfEmptyAnswer() {
        StreamIncompleteException ex = assertThrows(StreamIncompleteException.class,
                () -> anthropic("/anthropic/truncated").stream(req(), null),
                "无 message_stop + 无内容 + 无停因 = 流截断,不能当空答复返回");
        assertTrue(ex.getMessage().contains("message_stop"),
                "错误信息应说清缺了哪个终止哨兵,便于排查: " + ex.getMessage());
        // 可重试性由 WithRetryTest 从判定入口验证(行为断言强于读字段)
        assertTrue(WithRetry.shouldRetry(ex, 0) >= 0,
                "截断是瞬时/环境性故障,WithRetry 必须判定为可重试");
    }

    /** 网关返回 200 + HTML:必须报出 Content-Type 真相,而不是"空答复"。 */
    @Test
    void htmlLoginPageIsReportedAsNotEventStream() {
        StreamIncompleteException ex = assertThrows(StreamIncompleteException.class,
                () -> anthropic("/anthropic/html").stream(req(), null),
                "200 + text/html 是代理拦截页,不是模型响应");
        assertTrue(ex.getMessage().contains("text/html"),
                "错误信息应带上真实 Content-Type 便于排查: " + ex.getMessage());
    }

    /** 正常流:有内容 + message_stop → 一切照旧。 */
    @Test
    void completeAnthropicStreamStillWorks() throws Exception {
        AssistantTurn turn = anthropic("/anthropic/ok").stream(req(), null);
        assertNotNull(turn);
        assertEquals("end_turn", turn.stopReason());
        assertTrue(!turn.blocks().isEmpty(), "正常流的内容块不能被防护误伤");
    }

    /** 反向断言:截断但已有部分文本 → 返回部分内容,不抛错(否则会变成新的假警报)。 */
    @Test
    void truncatedStreamWithPartialContentStillReturnsText() throws Exception {
        AssistantTurn turn = anthropic("/anthropic/partial").stream(req(), null);
        assertNotNull(turn);
        assertTrue(!turn.blocks().isEmpty(),
                "已有部分内容时应照常返回(用户至少能看到已生成的部分),而不是报成故障");
    }

    /** OpenAI 兼容侧同口径:无 [DONE] + 无内容 + 无 finish_reason → 抛错。 */
    @Test
    void truncatedOpenAiStreamThrowsInsteadOfEmptyAnswer() {
        assertThrows(StreamIncompleteException.class,
                () -> openai("trunc").stream(req(), null),
                "无 [DONE] + 无内容 + 无 finish_reason = 流截断");
    }

    /** OpenAI 兼容侧:200 + HTML 同样被拦下。 */
    @Test
    void openAiHtmlLoginPageIsReported() {
        StreamIncompleteException ex = assertThrows(StreamIncompleteException.class,
                () -> openai("html").stream(req(), null));
        assertTrue(ex.getMessage().contains("text/html"), ex.getMessage());
    }

    /** OpenAI 兼容侧正常流不受影响。 */
    @Test
    void completeOpenAiStreamStillWorks() throws Exception {
        AssistantTurn turn = openai("ok").stream(req(), null);
        assertEquals("end_turn", turn.stopReason());
        assertTrue(!turn.blocks().isEmpty());
    }
}
