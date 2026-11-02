package dev.jclaudecode.llm;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.jclaudecode.model.ContentBlock;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Anthropic 流式 {@code tool_use} 的装配路径(补覆盖率 + 补一处真实缺口)。
 *
 * <p><b>为什么单独立类:这里曾是全仓最危险的一处无覆盖。</b>
 * {@code BlockBuilder} 只有 41.7% 覆盖,而全仓 1052 个测试里
 * {@code input_json_delta} 与 {@code thinking_delta} 出现 <b>0 次</b> ——
 * 也就是说,「Anthropic 流式响应如何变成一个 {@code ContentBlock.ToolUse}」
 * 这条路径<b>从未被任何测试真正走过</b>。而这恰恰是孤儿 {@code tool_use} 的产地:
 * 上游一旦在这里丢了 id/name/入参,下游 AgentLoop 会执行一个 id 为 null 的工具,
 * 或把 tool_use 写进会话却配不出 tool_result —— 会话永久卡死(notes/336)。
 *
 * <p>已有的 82 处 {@code "tool_use"} 命中全在<b>下游</b>(AgentLoop 用例直接构造
 * {@code new ContentBlock.ToolUse(...)},或校验会话 JSON 落盘),是"喂进去"的,
 * 不是"解析出来"的 —— 上游漏了它们照样绿。
 *
 * <p>另外 {@code BlockBuilder} 是 {@code AnthropicProvider} 的私有静态内部类,
 * 不能直接实例化,故走包私有构造器 {@code AnthropicProvider(URI, HttpClient, ...)}
 * + 本地 SSE 端点,与 {@code AnthropicProviderTest} 同一手法。
 */
class AnthropicToolUseStreamingTest {

    private static HttpServer server;
    private static String baseUrl;

    @BeforeAll
    static void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/messages", AnthropicToolUseStreamingTest::handle);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/messages";
    }

    @AfterAll
    static void stopServer() {
        if (server != null) server.stop(0);
    }

    /** 按 x-api-key 路由到不同场景,避免每个用例各建一个 server(端口泄漏的老教训)。 */
    private static void handle(HttpExchange ex) throws IOException {
        String key = ex.getRequestHeaders().getFirst("x-api-key");
        if (key == null) key = "";
        String body;
        switch (key) {
            case "frag" -> body = toolUseStream("toolu_01", "Read",
                    "{\"pa", "th\":\"/tmp/a", ".txt\",\"limit\":5}");
// 入参被劈在**转义引号**中间 —— 官方文档给的真实例子正是
// {"location":"San Fra} / n Francisco" / , C} / A"}
// 关键是转义反斜杠本身也不能被劈开(否则拼不回 \"),故这里用真实形状的片段。
case "split-string" -> body = toolUseStream("toolu_02", "Bash",
                    "{\"command\":\"echo \\\"he", "llo world\\\"\"}");
            case "no-delta" -> body = toolUseStream("toolu_03", "Todo");
            case "broken-json" -> body = toolUseStream("toolu_04", "Read", "{\"path\":");
            case "empty-obj" -> body = toolUseStream("toolu_05", "Read", "{}");
            case "thinking" -> body = stream(
                    blockStart(0, "{\"type\":\"thinking\",\"thinking\":\"\"}"),
                    blockDelta(0, "{\"type\":\"thinking_delta\",\"thinking\":\"先想\"}"),
                    blockStop(0), messageDelta("end_turn"), MESSAGE_STOP);
            case "mixed" -> body = stream(
                    blockStart(0, "{\"type\":\"text\",\"text\":\"\"}"),
                    blockDelta(0, "{\"type\":\"text_delta\",\"text\":\"先读文件\"}"),
                    blockStop(0),
                    blockStart(1, "{\"type\":\"tool_use\",\"id\":\"toolu_06\",\"name\":\"Read\",\"input\":{}}"),
                    blockDelta(1, inputJsonDelta("{\"path\":\"a.txt\"}")),
                    blockStop(1), messageDelta("tool_use"), MESSAGE_STOP);
            default -> body = stream(messageDelta("end_turn"), MESSAGE_STOP);
        }
        sse(ex, 200, body);
    }

    // ---- SSE 帧构造:每帧都是 "data: <json>\n\n" ----

    private static final String MESSAGE_START =
            "{\"type\":\"message_start\",\"message\":{\"id\":\"m\",\"model\":\"t\"}}";
    private static final String MESSAGE_STOP = "{\"type\":\"message_stop\"}";

    private static String blockStart(int index, String block) {
        return "{\"type\":\"content_block_start\",\"index\":" + index
                + ",\"content_block\":" + block + "}";
    }

    private static String blockDelta(int index, String delta) {
        return "{\"type\":\"content_block_delta\",\"index\":" + index
                + ",\"delta\":" + delta + "}";
    }

    private static String blockStop(int index) {
        return "{\"type\":\"content_block_stop\",\"index\":" + index + "}";
    }

    private static String messageDelta(String stopReason) {
        return "{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"" + stopReason + "\"}}";
    }

    /** 把入参片段编成 input_json_delta 的 delta(含 JSON 字符串转义)。 */
    private static String inputJsonDelta(String fragment) {
        return "{\"type\":\"input_json_delta\",\"partial_json\":" + jsonString(fragment) + "}";
    }

    private static String stream(String... frames) {
        StringBuilder sb = new StringBuilder();
        for (String f : frames) {
            sb.append("data: ").append(f).append("\n\n");
        }
        return sb.toString();
    }

    private static String toolUseStream(String id, String name, String... fragments) {
        String[] frames = new String[fragments.length + 4];
        frames[0] = blockStart(0, "{\"type\":\"tool_use\",\"id\":\"" + id
                + "\",\"name\":\"" + name + "\",\"input\":{}}");
        for (int i = 0; i < fragments.length; i++) {
            frames[i + 1] = blockDelta(0, inputJsonDelta(fragments[i]));
        }
        frames[fragments.length + 1] = blockStop(0);
        frames[fragments.length + 2] = messageDelta("tool_use");
        frames[fragments.length + 3] = MESSAGE_STOP;
        return stream(concat(MESSAGE_START, frames));
    }

    private static String[] concat(String head, String[] rest) {
        String[] out = new String[rest.length + 1];
        out[0] = head;
        System.arraycopy(rest, 0, out, 1, rest.length);
        return out;
    }

    /** 把片段编成 JSON 字符串字面量(含转义),让 JSON 碎片可以被劈在引号内部。 */
    private static String jsonString(String raw) {
        StringBuilder sb = new StringBuilder("\"");
        for (char c : raw.toCharArray()) {
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> sb.append(c);
            }
        }
        return sb.append('"').toString();
    }

    private static void sse(HttpExchange ex, int status, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/event-stream");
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

    private ContentBlock.ToolUse onlyToolUse(String key) throws Exception {
        var turn = provider(key).stream(req(), null);
        assertNotNull(turn);
        var tools = turn.blocks().stream()
                .filter(b -> b instanceof ContentBlock.ToolUse).toList();
        assertEquals(1, tools.size(), "应恰好产出一个 tool_use 块: " + turn.blocks());
        return (ContentBlock.ToolUse) tools.get(0);
    }

    /** 核心用例:碎片拼回的入参必须是完整可用的 id + name + 入参。 */
    @Test
    void fragmentedInputJsonIsAssembledIntoToolUse() throws Exception {
        var use = onlyToolUse("frag");

        assertEquals("toolu_01", use.id(), "tool_use id 必须从 content_block_start 原样透出");
        assertEquals("Read", use.name());
        assertEquals("/tmp/a.txt", use.input().path("path").asText());
        assertEquals(5, use.input().path("limit").asInt());
    }

    /**
     * 碎片恰好劈在字符串字面量内部(引号被劈开)。
     * 若实现按帧解析而非累积,这里会得到半截 JSON → 整轮崩掉。
     */
    @Test
    void fragmentSplitInsideStringLiteralStillParses() throws Exception {
        var use = onlyToolUse("split-string");

        assertEquals("echo \"hello world\"", use.input().path("command").asText(),
                "引号内部的碎片必须能拼回完整字符串");
    }

    /** tool_use 只有 start、没有任何 input_json_delta:入参应为空对象而非报错。 */
    @Test
    void toolUseWithoutAnyDeltaYieldsEmptyInput() throws Exception {
        var use = onlyToolUse("no-delta");

        assertEquals("toolu_03", use.id());
        assertEquals("Todo", use.name());
        assertTrue(use.input().isObject());
        assertEquals(0, use.input().size(), "无 delta 时入参应是空对象");
    }

    /**
     * 流中途断掉导致 JSON 不完整:不得抛异常中断整轮,而是产出带 _parse_error 的入参。
     * 工具会因参数不对返回错误,模型有机会自行修正 —— 好过整个 turn 崩掉。
     */
    @Test
    void truncatedJsonDegradesToParseErrorMarkerInsteadOfThrowing() throws Exception {
        var use = onlyToolUse("broken-json");

        assertEquals("toolu_04", use.id(), "解析失败也不该丢掉 id");
        assertTrue(use.input().has("_parse_error"),
                "应带 _parse_error 标记而非抛异常: " + use.input());
        assertTrue(use.input().path("_parse_error").asText().contains("\"path\":"),
                "原始碎片应留在 _parse_error 里便于诊断: " + use.input());
    }

    /** 空 JSON 对象是合法的"无参工具调用"。 */
    @Test
    void emptyObjectInputIsAccepted() throws Exception {
        var use = onlyToolUse("empty-obj");

        assertEquals(0, use.input().size());
        assertNull(use.input().get("_parse_error"));
    }

    /**
     * 缺 index 的流帧必须判为“丢弃”，不能归到 block 0（R546 / P3-1）。
     *
     * <p>旧实现写的是 {@code data.path("index").asInt()}：字段缺失时它**静默返回 0**，于是
     * 后一个块的入参碎片会被拼进第一个 tool_use —— 工具拿到别人的参数，且不报任何错。
     *
     * <p><b>为什么走纯函数而不搭 SSE 夹具</b>：本批一开先试过用夹具拼“多余碎片”做端到端验证，
     * 结果无论怎么变异实现（甚至 clean 重编译）用例都是绿的 —— 因为 Jackson 会“取第一个 JSON 值
     * + 忽略尾随内容”，把差异掩盖成一份看起来正常的入参。这正是仓内“用例看着对、其实测不到”的
     * 现行样本，所以改钉语义本身，不拿端到端充数。
     */
    @Test
    void requireIndexTreatsMissingIndexAsDropNotBlockZero() throws Exception {
        var mapper = new com.fasterxml.jackson.databind.json.JsonMapper();

        assertEquals(-1, AnthropicProvider.requireIndex(mapper.readTree(
                        "{\"type\":\"content_block_delta\",\"delta\":{\"type\":\"input_json_delta\",\"partial_json\":\"x\"}}")),
                "缺 index 必须返回 -1（调用方据此丢弃），归到 0 就是把别人的碎片拼进第一个块");
        assertEquals(-1, AnthropicProvider.requireIndex(mapper.readTree("{\"index\":null,\"delta\":{}}")),
                "index 为 null 同样按丢弃处理");
        assertEquals(-1, AnthropicProvider.requireIndex(mapper.readTree("{\"index\":\"2\",\"delta\":{}}")),
                "非数字 index 不猜意图，同样丢弃");
        assertEquals(3, AnthropicProvider.requireIndex(mapper.readTree(
                        "{\"type\":\"content_block_delta\",\"index\":3,\"delta\":{}}")),
                "带数字 index 时照常归位");
    }

    /** thinking_delta 累积后定稿为 Thinking 块,且 stop_reason 为 end_turn。 */
    @Test
    void thinkingDeltaIsAccumulated() throws Exception {
        var turn = provider("thinking").stream(req(), null);

        assertEquals("end_turn", turn.stopReason());
        var thinking = turn.blocks().stream()
                .filter(b -> b instanceof ContentBlock.Thinking).toList();
        assertEquals(1, thinking.size(), "应产出 Thinking 块: " + turn.blocks());
        assertEquals("先想", ((ContentBlock.Thinking) thinking.get(0)).thinking());
    }

    /**
     * 文本块与 tool_use 块共存,顺序保持 —— 真实响应就是混合的。
     * 同时验证 stop_reason 为 tool_use(AgentLoop 据此决定是否进工具轮次)。
     */
    @Test
    void textAndToolUseBlocksCoexistInOrder() throws Exception {
        var turn = provider("mixed").stream(req(), null);

        assertEquals("tool_use", turn.stopReason(),
                "stop_reason=tool_use 是 AgentLoop 进入工具轮次的依据");
        assertEquals(2, turn.blocks().size(), turn.blocks().toString());

        var text = turn.blocks().get(0);
        assertInstanceOf(ContentBlock.Text.class, text);
        assertEquals("先读文件", ((ContentBlock.Text) text).text());

        var use = (ContentBlock.ToolUse) turn.blocks().get(1);
        assertEquals("toolu_06", use.id());
        assertEquals("Read", use.name());
        assertEquals("a.txt", use.input().path("path").asText());
    }

    /** 无内容块的流:不应凭空造出块来。 */
    @Test
    void streamWithoutContentBlocksProducesNoBlocks() throws Exception {
        var turn = provider("none").stream(req(), null);

        assertNotNull(turn);
        assertTrue(turn.blocks().isEmpty(), "空流不应产出块: " + turn.blocks());
    }
}
