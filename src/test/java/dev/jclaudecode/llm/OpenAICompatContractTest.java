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
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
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
    private static final AtomicReference<CountDownLatch> STALL_RELEASE =
            new AtomicReference<>(new CountDownLatch(0));

    @BeforeAll
    static void start() {
        server = TestHttpServer.start();
        server.context("/v1/chat/completions", ex -> {
            LAST_BODY.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String auth = ex.getRequestHeaders().getFirst("Authorization");
            LAST_AUTH.set(auth);
            String scenario = auth != null && auth.startsWith("Bearer s:")
                    ? auth.substring("Bearer s:".length()) : "ok";
            if ("stall".equals(scenario)) {
                ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
                ex.sendResponseHeaders(200, 0);
                try (var os = ex.getResponseBody()) {
                    os.write("data: {\"choices\":[{\"delta\":{\"content\":\"partial\"}}]}\n\n"
                            .getBytes(StandardCharsets.UTF_8));
                    os.flush();
                    try {
                        STALL_RELEASE.get().await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                return;
            }
            if ("err300".equals(scenario)) {
                byte[] bytes = "{\"error\":\"multiple choices\"}".getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Type", "application/json");
                ex.sendResponseHeaders(300, bytes.length);
                try (var os = ex.getResponseBody()) {
                    os.write(bytes);
                }
                return;
            }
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
            case "outoforder" -> "data: {\"choices\":[{\"delta\":{\"tool_calls\":["
                    + "{\"index\":1,\"id\":\"call_b\",\"function\":{\"name\":\"Bash\",\"arguments\":\"{\\\"command\\\":\\\"ls\\\"}\"}}"
                    + "]},\"finish_reason\":null}]}\n\n"
                    + "data: {\"choices\":[{\"delta\":{\"tool_calls\":["
                    + "{\"index\":0,\"id\":\"call_a\",\"function\":{\"name\":\"Read\",\"arguments\":\"{\\\"path\\\":\\\"a.txt\\\"}\"}}"
                    + "]},\"finish_reason\":null}]}\n\n"
                    + "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"tool_calls\"}]}\n\n"
                    + "data: [DONE]\n\n";
            case "doneusage" -> "data: {\"choices\":[{\"delta\":{\"content\":\"x\"},\"finish_reason\":\"stop\"}]}\n\n"
                    + "data: [DONE]\n\n"
                    + "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":99,\"completion_tokens\":88}}\n\n";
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

    // ---------- 第 29 批：PIT 存活点定向补测 ----------

    @Test
    void includeUsageForHonorsEnvOverridesAndEndpointFallback() {
        String official = "https://api.openai.com/v1";
        String local = "http://127.0.0.1:1/v1";

        assertFalse(OpenAICompatProvider.includeUsageFor("0", official));
        assertFalse(OpenAICompatProvider.includeUsageFor("false", official));
        assertFalse(OpenAICompatProvider.includeUsageFor(" FALSE ", official),
                "strip + 忽略大小写后识别 false");
        assertTrue(OpenAICompatProvider.includeUsageFor("1", local),
                "env 显式开启应覆盖非官方端点默认");
        assertTrue(OpenAICompatProvider.includeUsageFor(" true ", local));
        assertTrue(OpenAICompatProvider.includeUsageFor(null, official));
        assertTrue(OpenAICompatProvider.includeUsageFor("  ", official));
        assertFalse(OpenAICompatProvider.includeUsageFor("  ", local));
        assertFalse(OpenAICompatProvider.includeUsageFor(null, null));
    }

    @Test
    void constructorBlankFieldsFallBackToDefaults() {
        OpenAICompatProvider injected = new OpenAICompatProvider("k", "   ", " \t ", client());
        assertEquals(OpenAICompatProvider.DEFAULT_MODEL, injected.info().model());
        assertTrue(injected.info().displayName().contains(OpenAICompatProvider.DEFAULT_BASE_URL),
                injected.info().displayName());
        assertTrue(injected.includeUsage(), "空白 baseUrl 回退官方默认后应默认开启 usage");

        OpenAICompatProvider created = OpenAICompatProvider.create("k", "   ", " \t ");
        assertEquals(OpenAICompatProvider.DEFAULT_MODEL, created.info().model());
        assertTrue(created.info().displayName().contains(OpenAICompatProvider.DEFAULT_BASE_URL),
                created.info().displayName());
        assertTrue(created.includeUsage());
    }

    @Test
    void fromEnvValuesValidatesKeyAndAppliesModelOverride() {
        IllegalStateException missing = assertThrows(IllegalStateException.class,
                () -> OpenAICompatProvider.fromEnvValues(null, "http://x/v1", "m", null));
        assertTrue(missing.getMessage().contains("OPENAI_API_KEY"), missing.getMessage());
        assertThrows(IllegalStateException.class,
                () -> OpenAICompatProvider.fromEnvValues("   ", "http://x/v1", "m", null));

        OpenAICompatProvider override = OpenAICompatProvider.fromEnvValues(
                "k", "http://example/v1", "env-model", "cli-model");
        assertEquals("cli-model", override.info().model(), "CLI 覆盖优先于 env 模型");

        OpenAICompatProvider envModel = OpenAICompatProvider.fromEnvValues(
                "k", "http://example/v1", "env-model", "   ");
        assertEquals("env-model", envModel.info().model(), "空白覆盖回落 env 模型");
        assertTrue(envModel.info().displayName().contains("http://example/v1"));
    }

    @Test
    void imageOnlyUserMessageProducesSingleImagePart() throws Exception {
        Message imageOnly = new Message(Role.USER, List.of(
                new ContentBlock.Image("image/png", "QUJD", null)));
        provider("ok").stream(new TurnRequest(null, List.of(imageOnly), List.of(), 64), null);

        JsonNode content = lastBody().path("messages").get(0).path("content");
        assertTrue(content.isArray(), content.toString());
        assertEquals(1, content.size(), "只有图片时不应生成空的 text part: " + content);
        assertEquals("image_url", content.get(0).path("type").asText());
    }

    @Test
    void toolResultOnlyUserMessageProducesNoExtraUserMessage() throws Exception {
        Message toolOnly = new Message(Role.USER, List.of(ContentBlock.ToolResult.ok("call_1", "body")));
        provider("ok").stream(new TurnRequest(null, List.of(toolOnly), List.of(), 64), null);

        JsonNode messages = lastBody().path("messages");
        assertEquals(1, messages.size(), "只有工具结果时不应再产出空 user 消息: " + messages);
        assertEquals("tool", messages.get(0).path("role").asText());
        assertEquals("call_1", messages.get(0).path("tool_call_id").asText());
    }

    @Test
    void assistantWithoutToolCallsOmitsToolCallsField() throws Exception {
        List<Message> history = List.of(
                Message.userText("hi"),
                new Message(Role.ASSISTANT, List.of(new ContentBlock.Text("plain"))));
        provider("ok").stream(new TurnRequest(null, history, List.of(), 64), null);

        JsonNode assistant = lastBody().path("messages").get(1);
        assertEquals("assistant", assistant.path("role").asText());
        assertEquals("plain", assistant.path("content").asText());
        assertFalse(assistant.has("tool_calls"), "无工具调用时不得写 tool_calls 字段");
    }

    @Test
    void nullToolsListOmitsToolsField() throws Exception {
        provider("ok").stream(new TurnRequest(null, List.of(Message.userText("hi")), null, 64), null);
        assertTrue(lastBody().path("tools").isMissingNode());
    }

    @Test
    void status300IsTreatedAsHttpError() {
        HttpStatusException ex = assertThrows(HttpStatusException.class,
                () -> provider("err300").stream(new TurnRequest(null,
                        List.of(Message.userText("hi")), List.of(), 64), null));
        assertEquals(300, ex.statusCode(), ">=300 均应按 HTTP 错误处理");
    }

    @Test
    void doneSentinelStopsBeforeTrailingUsageFrame() throws Exception {
        AssistantTurn turn = provider("doneusage").stream(
                new TurnRequest(null, List.of(Message.userText("hi")), List.of(), 64), null);

        assertEquals("end_turn", turn.stopReason());
        assertEquals(-1, turn.usage().inputTokens(), "看到 [DONE] 后不得继续消费尾随 usage 帧");
        assertEquals(-1, turn.usage().outputTokens());
    }

    @Test
    void outOfOrderToolCallIndexesAreSorted() throws Exception {
        AssistantTurn turn = provider("outoforder").stream(
                new TurnRequest(null, List.of(Message.userText("hi")), List.of(), 64), null);

        List<String> names = turn.blocks().stream()
                .filter(b -> b instanceof ContentBlock.ToolUse)
                .map(b -> ((ContentBlock.ToolUse) b).name())
                .toList();
        assertEquals(List.of("Read", "Bash"), names, "工具调用应按 index 排序而非到达顺序");
    }

    @Test
    void cancelledListenerAbortsStream() {
        ChatProvider.Listener cancelled = new ChatProvider.Listener() {
            @Override
            public void onTextDelta(String text) {
            }

            @Override
            public boolean isCancelled() {
                return true;
            }
        };
        assertThrows(CancellationException.class, () -> provider("ok").stream(
                new TurnRequest(null, List.of(Message.userText("hi")), List.of(), 64), cancelled));
    }

    @Test
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void stalledSseBodyHitsIdleWatchdog() {
        String key = "jcc.api.idle.timeout.ms";
        String previous = System.getProperty(key);
        CountDownLatch release = new CountDownLatch(1);
        STALL_RELEASE.set(release);
        try {
            System.setProperty(key, "250");
            long start = System.nanoTime();
            IOException ex = assertThrows(IOException.class, () -> provider("stall").stream(
                    new TurnRequest(null, List.of(Message.userText("hi")), List.of(), 64), null));
            long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
            assertTrue(ex.getMessage().contains("模型响应中断"), ex.getMessage());
            assertTrue(ex.getMessage().contains("250ms"), ex.getMessage());
            assertTrue(elapsedMs < 3_000, "空闲看门狗应有界返回，实际 " + elapsedMs + "ms");
        } finally {
            if (previous == null) {
                System.clearProperty(key);
            } else {
                System.setProperty(key, previous);
            }
            release.countDown();
            STALL_RELEASE.set(new CountDownLatch(0));
        }
    }
}