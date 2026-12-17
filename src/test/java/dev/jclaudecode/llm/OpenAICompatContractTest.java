package dev.jclaudecode.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;
import dev.jclaudecode.model.Role;
import dev.jclaudecode.testing.TestHttpServer;
import dev.jclaudecode.tool.ToolSpec;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 28 批：OpenAI 兼容协议契约测试（请求体映射 + SSE 边界分支）。
 *
 * <p>既有测试覆盖了正常文本流、单个工具调用碎片、多 index/无 index 归集与图片。
 * 这里补齐请求序列化（system/assistant/tool_result/tools 空描述）与消费侧边界：
 * usage 帧、SSE error 帧、缺 [DONE] 截断、坏工具入参、停因映射、缺 id 兜底。
 * 全部走本地 HttpServer，不联网、不 mock。
 */
class OpenAICompatContractTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

    private static TestHttpServer server;
    private static String baseUrl;
    private static final AtomicReference<String> LAST_BODY = new AtomicReference<>();
    private static final AtomicReference<String> LAST_AUTH = new AtomicReference<>();

    @BeforeAll
    static void start() {
        server = TestHttpServer.start();
        server.context("/v1/chat/completions", ex -> {
            LAST_BODY.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String auth = ex.getRequestHeaders().getFirst("Authorization");
            LAST_AUTH.set(auth);
            String scenario = auth != null && auth.startsWith("Bearer s:")
                    ? auth.substring("Bearer s:".length()) : "ok";
            byte[] bytes = response(scenario).getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
            ex.sendResponseHeaders(200, bytes.length);
            try (var os = ex.getResponseBody()) {
                os.write(bytes);
            }
        });
        baseUrl = server.url("/v1");
    }

    @AfterAll
    static void stop() {
        if (server != null) {
            server.close();
        }
    }

    private static String response(String scenario) {
        return switch (scenario) {
            case "ok" -> "data: {\"choices\":[{\"delta\":{\"content\":\"ok\"}}]}\n\n"
                    + "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n"
                    + "data: [DONE]\n\n";
            case "usage" -> "data: {\"choices\":[{\"delta\":{\"content\":\"hi\"}}]}\n\n"
                    + "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n"
                    + "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":11,\"completion_tokens\":7}}\n\n"
                    + "data: [DONE]\n\n";
            case "error" -> "data: {\"error\":{\"type\":\"rate_limit_error\",\"message\":\"slow down\"}}\n\n"
                    + "data: [DONE]\n\n";
            case "truncated" -> "data: {\"choices\":[{\"delta\":{},\"finish_reason\":null}]}\n\n";
            case "badargs" -> "data: {\"choices\":[{\"delta\":{\"tool_calls\":["
                    + "{\"index\":0,\"id\":\"t1\",\"function\":{\"name\":\"Read\",\"arguments\":\"{not-json\"}}"
                    + "]},\"finish_reason\":\"tool_calls\"}]}\n\ndata: [DONE]\n\n";
            case "missingid" -> "data: {\"choices\":[{\"delta\":{\"tool_calls\":["
                    + "{\"index\":0,\"function\":{\"name\":\"Read\",\"arguments\":\"{}\"}}"
                    + "]},\"finish_reason\":\"tool_calls\"}]}\n\ndata: [DONE]\n\n";
            case "length" -> "data: {\"choices\":[{\"delta\":{\"content\":\"cut\"},\"finish_reason\":\"length\"}]}\n\n"
                    + "data: [DONE]\n\n";
            case "filter" -> "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"content_filter\"}]}\n\n"
                    + "data: [DONE]\n\n";
            case "weird" -> "data: {\"choices\":[{\"delta\":{\"content\":\"x\"},\"finish_reason\":\"weird_reason\"}]}\n\n"
                    + "data: [DONE]\n\n";
            default -> throw new IllegalArgumentException("unknown scenario: " + scenario);
        };
    }

    private static HttpClient client() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    private static OpenAICompatProvider provider(String scenario) {
        return new OpenAICompatProvider("s:" + scenario, baseUrl, "gpt-4o-mini", client());
    }

    private static JsonNode lastBody() throws Exception {
        return MAPPER.readTree(LAST_BODY.get());
    }

    // ---------- 请求体映射 ----------

    @Test
    void requestSerializesFullConversationToolsAndAuth() throws Exception {
        ObjectNode schema = NODES.objectNode().put("type", "object");
        schema.putObject("properties").putObject("path").put("type", "string");

        List<Message> history = List.of(
                Message.userText("hello"),
                new Message(Role.ASSISTANT, List.of(
                        new ContentBlock.Text("calling"),
                        new ContentBlock.Thinking("hidden-reasoning", null),
                        ContentBlock.ToolUse.withInput("call_1", "Read", NODES.objectNode().put("path", "a.txt")),
                        ContentBlock.ToolUse.withInput("call_2", "Bash", NODES.objectNode().put("command", "ls")))),
                new Message(Role.USER, List.of(
                        ContentBlock.ToolResult.ok("call_1", "file body"),
                        ContentBlock.ToolResult.error("call_2", "denied"),
                        new ContentBlock.Text("continue"))));

        TurnRequest request = new TurnRequest("sys prompt", history,
                List.of(new ToolSpec("Read", "read file", schema, true, false)), 256);
        List<String> deltas = new ArrayList<>();
        AtomicReference<AssistantTurn> finished = new AtomicReference<>();
        provider("ok").stream(request, new ChatProvider.Listener() {
            @Override
            public void onTextDelta(String text) {
                deltas.add(text);
            }

            @Override
            public void onTurnFinished(AssistantTurn turn) {
                finished.set(turn);
            }
        });

        assertEquals("Bearer s:ok", LAST_AUTH.get(), "Authorization 应带 Bearer key");
        JsonNode body = lastBody();
        assertEquals("gpt-4o-mini", body.path("model").asText());
        assertTrue(body.path("stream").asBoolean());
        int limit = body.has("max_tokens")
                ? body.path("max_tokens").asInt() : body.path("max_completion_tokens").asInt();
        assertEquals(256, limit, "token 上限应按模型方言落到正确字段");
        assertTrue(body.path("stream_options").isMissingNode(), "本地端点默认不请求 usage");

        JsonNode messages = body.path("messages");
        assertEquals(6, messages.size(), "system + user + assistant + 2 tool + user: " + messages);
        assertEquals("system", messages.get(0).path("role").asText());
        assertEquals("sys prompt", messages.get(0).path("content").asText());

        assertEquals("user", messages.get(1).path("role").asText());
        assertEquals("hello", messages.get(1).path("content").asText());

        JsonNode assistant = messages.get(2);
        assertEquals("assistant", assistant.path("role").asText());
        assertEquals("calling", assistant.path("content").asText());
        assertEquals(2, assistant.path("tool_calls").size());
        JsonNode firstCall = assistant.path("tool_calls").get(0);
        assertEquals("call_1", firstCall.path("id").asText());
        assertEquals("function", firstCall.path("type").asText());
        assertEquals("Read", firstCall.path("function").path("name").asText());
        assertEquals("{\"path\":\"a.txt\"}", firstCall.path("function").path("arguments").asText());
        assertFalse(body.toString().contains("hidden-reasoning"), "thinking 块在 OpenAI 协议应丢弃");

        JsonNode tool1 = messages.get(3);
        assertEquals("tool", tool1.path("role").asText());
        assertEquals("call_1", tool1.path("tool_call_id").asText());
        assertEquals("file body", tool1.path("content").asText());

        JsonNode tool2 = messages.get(4);
        assertEquals("tool", tool2.path("role").asText());
        assertEquals("call_2", tool2.path("tool_call_id").asText());
        assertEquals("denied", tool2.path("content").asText());

        JsonNode followup = messages.get(5);
        assertEquals("user", followup.path("role").asText());
        assertEquals("continue", followup.path("content").asText());

        JsonNode tools = body.path("tools");
        assertEquals(1, tools.size());
        JsonNode fn = tools.get(0).path("function");
        assertEquals("Read", fn.path("name").asText());
        assertEquals("read file", fn.path("description").asText());
        assertEquals("object", fn.path("parameters").path("type").asText());

        assertEquals(List.of("ok"), deltas, "文本增量应逐帧回调");
        assertNotNull(finished.get(), "读完应回调 onTurnFinished");
        assertEquals("end_turn", finished.get().stopReason());
    }

    @Test
    void blankSystemAndEmptyToolsAreOmitted() throws Exception {
        provider("ok").stream(new TurnRequest("   ", List.of(Message.userText("hi")), List.of(), 64), null);

        JsonNode body = lastBody();
        assertEquals(1, body.path("messages").size(), "空白 system 不生成 system 消息");
        assertEquals("user", body.path("messages").get(0).path("role").asText());
        assertTrue(body.path("tools").isMissingNode(), "空工具列表不写 tools 字段");
    }

    @Test
    void toolWithoutDescriptionOmitsDescriptionField() throws Exception {
        ObjectNode schema = NODES.objectNode().put("type", "object");
        provider("ok").stream(new TurnRequest(null, List.of(Message.userText("hi")),
                List.of(new ToolSpec("Ls", "  ", schema, true, false)), 64), null);

        JsonNode fn = lastBody().path("tools").get(0).path("function");
        assertEquals("Ls", fn.path("name").asText());
        assertFalse(fn.has("description"), "空白描述不写 description 字段");
        assertEquals("object", fn.path("parameters").path("type").asText());
    }

    @Test
    void assistantWithoutTextSerializesNullContent() throws Exception {
        List<Message> history = List.of(
                Message.userText("hi"),
                new Message(Role.ASSISTANT, List.of(
                        ContentBlock.ToolUse.withInput("call_1", "Read", NODES.objectNode().put("path", "a.txt")))),
                new Message(Role.USER, List.of(ContentBlock.ToolResult.ok("call_1", "body"))));
        provider("ok").stream(new TurnRequest(null, history, List.of(), 64), null);

        JsonNode assistant = lastBody().path("messages").get(1);
        assertTrue(assistant.path("content").isNull(), "无文本 assistant content 必须显式 null");
        assertEquals(1, assistant.path("tool_calls").size());
    }

    @Test
    void includeUsageDefaultsToOfficialEndpointOnly() {
        assertFalse(new OpenAICompatProvider("k", "http://127.0.0.1:1/v1", "m", client()).includeUsage(),
                "本地/自建网关默认不请求 usage");
        assertTrue(new OpenAICompatProvider("k", "https://api.openai.com/v1", "m", client()).includeUsage(),
                "官方端点默认开启 include_usage");
        assertTrue(new OpenAICompatProvider("k", null, "m", client()).includeUsage(),
                "baseUrl 为 null 回退官方默认");
    }

    // ---------- SSE 边界分支 ----------

    @Test
    void usageFramePopulatesTokenCounts() throws Exception {
        AssistantTurn turn = provider("usage").stream(
                new TurnRequest(null, List.of(Message.userText("hi")), List.of(), 64), null);

        assertEquals(11, turn.usage().inputTokens(), "prompt_tokens 应落到 inputTokens");
        assertEquals(7, turn.usage().outputTokens(), "completion_tokens 应落到 outputTokens");
        assertEquals("end_turn", turn.stopReason());
    }

    @Test
    void sseErrorFrameThrowsStructuredExceptionWhenNoContent() {
        SseStreamException ex = assertThrows(SseStreamException.class,
                () -> provider("error").stream(new TurnRequest(null, List.of(Message.userText("hi")),
                        List.of(), 64), null));
        assertEquals("rate_limit_error", ex.errorType());
        assertTrue(ex.retryable(), "限流错误应可重试");
        assertTrue(ex.getMessage().contains("slow down"), ex.getMessage());
    }

    @Test
    void streamWithoutDoneAndEmptyThrowsStreamIncomplete() {
        StreamIncompleteException ex = assertThrows(StreamIncompleteException.class,
                () -> provider("truncated").stream(new TurnRequest(null, List.of(Message.userText("hi")),
                        List.of(), 64), null));
        assertTrue(ex.detail().contains("[DONE]"), "缺终止哨兵应明确提示: " + ex.detail());
    }

    @Test
    void malformedToolArgumentsBecomeParseErrorObject() throws Exception {
        AssistantTurn turn = provider("badargs").stream(
                new TurnRequest(null, List.of(Message.userText("hi")), List.of(), 64), null);

        assertEquals("tool_use", turn.stopReason());
        ContentBlock.ToolUse tool = turn.blocks().stream()
                .filter(b -> b instanceof ContentBlock.ToolUse)
                .map(b -> (ContentBlock.ToolUse) b).findFirst().orElseThrow();
        assertEquals("{not-json", tool.input().path("_parse_error").asText(),
                "坏 JSON 不应静默丢参，应保留原文供排查");
    }

    @Test
    void missingToolCallIdFallsBackToStableSyntheticId() throws Exception {
        AssistantTurn turn = provider("missingid").stream(
                new TurnRequest(null, List.of(Message.userText("hi")), List.of(), 64), null);

        ContentBlock.ToolUse tool = turn.blocks().stream()
                .filter(b -> b instanceof ContentBlock.ToolUse)
                .map(b -> (ContentBlock.ToolUse) b).findFirst().orElseThrow();
        assertEquals("call_0", tool.id(), "缺 id 时应按 index 合成稳定 id");
        assertEquals("Read", tool.name());
    }

    @Test
    void finishReasonMappingsCoverLengthFilterAndUnknownPassthrough() throws Exception {
        TurnRequest req = new TurnRequest(null, List.of(Message.userText("hi")), List.of(), 64);

        assertEquals("max_tokens", provider("length").stream(req, null).stopReason());
        assertEquals("content_filter", provider("filter").stream(req, null).stopReason());
        assertEquals("weird_reason", provider("weird").stream(req, null).stopReason(),
                "未知停因应原样透传而不是静默变成 end_turn");
    }
}