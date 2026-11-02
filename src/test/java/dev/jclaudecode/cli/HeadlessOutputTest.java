package dev.jclaudecode.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 无头输出三格式(notes/333,学自 soloncode-ref run-headless-mode.md 的
 * text/json/stream-json 约定):默认 json 必须与改造前逐字一致,stream-json 事件可配对。
 */
class HeadlessOutputTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static PrintStream stream(ByteArrayOutputStream bos) {
        return new PrintStream(bos, true, StandardCharsets.UTF_8);
    }

    private static String text(ByteArrayOutputStream bos) {
        return bos.toString(StandardCharsets.UTF_8);
    }

    @Test
    void jsonIsDefaultAndBackwardCompatible() {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        HeadlessOutput out = new HeadlessOutput(Cli.FORMAT_JSON, stream(bos), "s1", "m1", List.of("Read"));
        out.init();
        out.text("你好");
        out.onToolStart("Read", JsonNodeFactory.instance.objectNode().put("file_path", "a.txt"));
        out.onToolEnd("Read", "call_1", true, "内容预览");
        out.result("你好", "end_turn", 2);

        // 与 notes/333 之前逐字一致:旧 CI 消费方不能因为新增格式而破
        assertEquals("{\"stopReason\":\"end_turn\",\"toolTurns\":2,\"text\":\"你好\"}",
                text(bos).strip(), "json 格式只应有一行结果,不含 init/工具事件");
    }

    @Test
    void textFormatPrintsFinalTextOnly() {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        HeadlessOutput out = new HeadlessOutput(Cli.FORMAT_TEXT, stream(bos), "s1", "m1", List.of());
        out.init();
        out.text("中途增量");
        out.result("最终答复", "end_turn", 3);

        assertEquals("最终答复", text(bos).strip(), "text 格式只打印最终结果");
    }

    @Test
    void streamJsonEmitsOrderedEvents() throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        HeadlessOutput out = new HeadlessOutput(Cli.FORMAT_STREAM_JSON, stream(bos),
                "sess-9", "claude-sonnet-4-6", List.of("Read", "Grep"));
        out.init();
        out.text("正在分析");
        out.onToolStart("Read", JsonNodeFactory.instance.objectNode().put("file_path", "A.java"));
        out.onToolEnd("Read", "call_1", true, "文件内容");
        out.onToolStart("Grep", JsonNodeFactory.instance.objectNode().put("pattern", "foo"));
        out.onToolEnd("Grep", "call_2", false, "被拒绝");
        out.result("结论", "end_turn", 2);

        List<JsonNode> events = text(bos).lines()
                .filter(l -> !l.isBlank())
                .map(l -> {
                    try {
                        return MAPPER.readTree(l);
                    } catch (Exception e) {
                        throw new AssertionError("事件不是合法 JSON: " + l, e);
                    }
                })
                .toList();

        // init + text + (tool_use + tool_result)×2 + result = 7
        assertEquals(7, events.size(), "事件数不对,实际: " + text(bos));
        assertEquals("system", events.get(0).get("type").asText());
        assertEquals("init", events.get(0).get("subtype").asText());
        assertEquals("sess-9", events.get(0).get("session_id").asText());
        assertEquals("claude-sonnet-4-6", events.get(0).get("model").asText());
        assertTrue(events.get(0).get("tools").toString().contains("Grep"));

        JsonNode textEv = events.get(1);
        assertEquals("assistant", textEv.get("type").asText());
        assertEquals("正在分析",
                textEv.get("message").get("content").get(0).get("text").asText());

        JsonNode use = events.get(2);
        assertEquals("assistant", use.get("type").asText());
        JsonNode useBlock = use.get("message").get("content").get(0);
        assertEquals("tool_use", useBlock.get("type").asText());
        assertEquals("call_1", useBlock.get("id").asText());
        assertEquals("Read", useBlock.get("name").asText());
        assertEquals("A.java", useBlock.get("input").get("file_path").asText(),
                "tool_use 必须带上 onToolStart 时的入参");

        JsonNode res = events.get(3);
        assertEquals("user", res.get("type").asText());
        JsonNode resBlock = res.get("message").get("content").get(0);
        assertEquals("tool_result", resBlock.get("type").asText());
        assertEquals("call_1", resBlock.get("tool_use_id").asText(), "结果必须与 tool_use 同 id");
        assertFalse(resBlock.get("is_error").asBoolean());

        JsonNode failRes = events.get(5);
        assertEquals("user", failRes.get("type").asText());
        assertTrue(failRes.get("message").get("content").get(0).get("is_error").asBoolean(),
                "失败的工具结果必须标 is_error");

        JsonNode result = events.get(6);
        assertEquals("result", result.get("type").asText());
        assertEquals("结论", result.get("result").asText());
        assertEquals("sess-9", result.get("session_id").asText());
        assertEquals("end_turn", result.get("stop_reason").asText());
        assertEquals(2, result.get("tool_turns").asInt());
        assertTrue(result.has("duration_ms"));
    }

    @Test
    void streamJsonErrorIsAnEventNotStderr() {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        HeadlessOutput out = new HeadlessOutput(Cli.FORMAT_STREAM_JSON, stream(bos), null, null, List.of());
        out.error("API rate limit exceeded");

        String line = text(bos).strip();
        assertTrue(line.contains("\"type\":\"error\""), "stream-json 的错误必须走事件通道: " + line);
        assertTrue(line.contains("API rate limit exceeded"));
    }

    @Test
    void jsonErrorStillGoesToStderr() {
        ByteArrayOutputStream errBos = new ByteArrayOutputStream();
        PrintStream originErr = System.err;
        try {
            System.setErr(stream(errBos));
            new HeadlessOutput(Cli.FORMAT_JSON, stream(new ByteArrayOutputStream()), null, null, List.of())
                    .error("连接失败");
        } finally {
            System.setErr(originErr);
        }
        assertTrue(errBos.toString(StandardCharsets.UTF_8).contains("连接失败"),
                "非流式格式的错误沿用 stderr 文案");
    }

    @Test
    void compactionOnlyShowsInStream() {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        HeadlessOutput streamOut = new HeadlessOutput(Cli.FORMAT_STREAM_JSON, stream(bos), null, null, List.of());
        streamOut.onCompaction("摘要预览", 4);
        assertTrue(text(bos).contains("compaction"));

        ByteArrayOutputStream jsonBos = new ByteArrayOutputStream();
        HeadlessOutput jsonOut = new HeadlessOutput(Cli.FORMAT_JSON, stream(jsonBos), null, null, List.of());
        jsonOut.init();
        jsonOut.onCompaction("摘要预览", 4);
        assertEquals("", text(jsonBos).strip(), "json 格式不该输出压缩事件");
    }

    @Test
    void toolEventsFromConcurrentThreadsStayWellFormed() throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        HeadlessOutput out = new HeadlessOutput(Cli.FORMAT_STREAM_JSON, stream(bos), null, null, List.of());
        int n = 8;
        Thread[] threads = new Thread[n];
        for (int i = 0; i < n; i++) {
            String id = "call_" + i;
            threads[i] = Thread.ofVirtual().unstarted(() -> {
                out.onToolStart("Read", JsonNodeFactory.instance.objectNode().put("i", id));
                out.onToolEnd("Read", id, true, "ok-" + id);
            });
        }
        for (Thread t : threads) {
            t.start();
        }
        for (Thread t : threads) {
            t.join();
        }
        long pairs = text(bos).lines().filter(l -> l.contains("\"tool_use\"")).count();
        assertEquals(n, pairs, "并发回调下每个 tool_use 都应完整输出一行");
        for (int i = 0; i < n; i++) {
            assertTrue(text(bos).contains("\"id\":\"call_" + i + "\""), "call_" + i + " 丢失");
        }
    }

    @Test
    void nullSafeOnMissingMeta() {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        HeadlessOutput out = new HeadlessOutput(Cli.FORMAT_STREAM_JSON, stream(bos), null, null, null);
        out.init();
        out.text(null);
        out.onToolEnd("Read", "x", true, null);
        out.result(null, "end_turn", 0);
        assertNotNull(text(bos));
        assertTrue(text(bos).contains("\"type\":\"result\""), "缺少 meta 也要能出结果事件");
    }

    @Test
    void jsonEscapesControlCharsIntoValidSingleLine() throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        HeadlessOutput out = new HeadlessOutput(Cli.FORMAT_JSON, stream(bos), "s2", "m1", List.of());
        // 助手终态文本几乎总带换行/制表/回车——默认 json 必须把控制符转义掉,
        // 否则一行里露出裸字符,CI 消费方(如 jq)一解析就炸
        out.result("第一行\n\t带制表\r第二行", "end_turn", 1);

        String line = text(bos).strip();
        assertFalse(line.contains("\n"), "json 结果必须仍是单行,不能有真实换行: " + line);
        // 能 parse 就证明控制符已被正确转义;asText 还原后应与原文一致(转义可逆)
        JsonNode node = MAPPER.readTree(line);
        assertEquals("第一行\n\t带制表\r第二行", node.get("text").asText(),
                "转义后解析应还原出原文");
    }

    @Test
    void jsonEscapesEveryControlCharNotJustThree() throws Exception {
        // R544(P1-1)：JSON 要求**所有** U+0000–U+001F 都转义，而手写的 Cli.escape 只处理 \n \r \t。
        // 上面那条用例恰好只喂这三个已处理的字符 —— 缺陷存在时它照样绿（本仓“覆盖率不等于验证”的典型）。
        // 触发面真实存在：工具输出带颜色（ESC）被模型复述 → 默认 json 出口产出非法 JSON，而退出码仍是 0。
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        HeadlessOutput out = new HeadlessOutput(Cli.FORMAT_JSON, stream(bos), "s1", "m1", List.of());
        String nasty = "a\u001B[31mB\u0007C\u000BD\u000CE\u0000F";
        out.result(nasty, "end_turn", 1);
        String line = text(bos).strip();
        assertFalse(line.contains("\u001B"), "json 行不得出现裸 ESC: " + line);
        assertFalse(line.contains("\u0007") || line.contains("\u000C") || line.contains("\u0000"),
                "BEL/FF/NUL 同样不得裸奔: " + line);
        JsonNode node = MAPPER.readTree(line);           // 旧实现在这一行就抛 JsonParseException
        assertEquals(nasty, node.get("text").asText(), "全部 C0 控制符必须可逆转义");
    }
}
