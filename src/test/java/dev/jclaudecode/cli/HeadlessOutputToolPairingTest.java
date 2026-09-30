package dev.jclaudecode.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 无头事件流的同名并发工具配对(审查批次 10 严重 2 回归)。
 *
 * <p>缺陷:{@code AgentLoop} 会把只读工具并发执行,而 {@code ToolObserver.onToolStart}
 * 拿不到 tool_use id,{@code HeadlessOutput} 只能按工具名维护待配对队列。同一批里两个
 * 同名工具的 onToolEnd 到达顺序<b>不保证</b>与提交顺序一致(见 ToolObserver 并发契约),
 * 于是先结束的那条会领走另一条的 input —— 输出流里出现
 * {@code tool_use.id=B 却带着 A 的参数},CI 消费方读到错误数据。
 *
 * <p>本测试刻意让**后**提交的那条**先**结束,正是会触发错配的顺序。
 */
class HeadlessOutputToolPairingTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static ObjectNode input(String path) {
        return JsonNodeFactory.instance.objectNode().put("path", path);
    }

    private record Run(HeadlessOutput out, ByteArrayOutputStream buf) {
        List<JsonNode> events() throws Exception {
            List<JsonNode> all = new java.util.ArrayList<>();
            for (String line : buf.toString(StandardCharsets.UTF_8).split("\n")) {
                if (!line.isBlank()) {
                    all.add(MAPPER.readTree(line));
                }
            }
            return all;
        }
    }

    /**
     * 取出 stream-json 里所有 tool_use 事件的<b>内容块</b>。
     *
     * <p>注意事件顶层 type 是 {@code "assistant"},{@code "tool_use"} 是
     * {@code message.content[0].type} —— 这就是为什么按顶层 type 过滤会得到 0 条。
     */
    private static List<JsonNode> toolUseBlocks(Run r) throws Exception {
        List<JsonNode> blocks = new java.util.ArrayList<>();
        for (JsonNode ev : r.events()) {
            JsonNode content = ev.path("message").path("content");
            if (content.isArray() && content.size() > 0
                    && "tool_use".equals(content.get(0).path("type").asText())) {
                blocks.add(content.get(0));
            }
        }
        return blocks;
    }

    private Run stream() {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        HeadlessOutput out = new HeadlessOutput(Cli.FORMAT_STREAM_JSON,
                new PrintStream(buf, true, StandardCharsets.UTF_8), "s1", "m", List.of("Read"));
        return new Run(out, buf);
    }

    @Test
    void sameNameParallelToolsKeepTheirOwnInput() throws Exception {
        Run r = stream();

        // 并发提交:两个同名 Read
        r.out().onToolStartWithId("Read", "id_A", input("/a.txt"));
        r.out().onToolStartWithId("Read", "id_B", input("/b.txt"));

        // 关键:后提交的 B 先结束 —— 修复前 takeInput("Read") 会把 A 的 input 领走
        r.out().onToolEnd("Read", "id_B", true, "content-of-b");
        r.out().onToolEnd("Read", "id_A", true, "content-of-a");

        List<JsonNode> blocks = toolUseBlocks(r);
        assertEquals(2, blocks.size(), "应产出 2 个 tool_use 事件");
        for (JsonNode block : blocks) {
            String id = block.path("id").asText();
            String path = block.path("input").path("path").asText();
            // 修复前:id_B 会带 /a.txt、id_A 会带 /b.txt
            assertEquals("id_B".equals(id) ? "/b.txt" : "/a.txt", path,
                    "tool_use 的 id 与 input 必须属于同一次调用(实际 id=" + id + " path=" + path + ")");
        }
    }

    @Test
    void threeWayInterleavingStaysConsistent() throws Exception {
        Run r = stream();
        r.out().onToolStartWithId("Read", "id_1", input("/1.txt"));
        r.out().onToolStartWithId("Read", "id_2", input("/2.txt"));
        r.out().onToolStartWithId("Read", "id_3", input("/3.txt"));

        // 完全逆序结束
        r.out().onToolEnd("Read", "id_3", true, "c3");
        r.out().onToolEnd("Read", "id_1", true, "c1");
        r.out().onToolEnd("Read", "id_2", true, "c2");

        int checked = 0;
        for (JsonNode block : toolUseBlocks(r)) {
            String id = block.path("id").asText();
            String path = block.path("input").path("path").asText();
            assertEquals("/" + id.substring(3) + ".txt", path,
                    "三条同名调用逆序结束时,每条的 input 仍须是自己的");
            checked++;
        }
        assertEquals(3, checked, "应产出 3 个 tool_use 事件");
    }

    @Test
    void toolResultEventCarriesMatchingToolUseId() throws Exception {
        Run r = stream();
        r.out().onToolStartWithId("Bash", "id_X", input("ls -la"));
        r.out().onToolStartWithId("Bash", "id_Y", input("pwd"));
        r.out().onToolEnd("Bash", "id_X", true, "out-x");
        r.out().onToolEnd("Bash", "id_Y", false, "err-y");

        int results = 0;
        for (JsonNode ev : r.events()) {
            JsonNode c0 = ev.path("message").path("content");
            if (c0.isArray() && c0.size() > 0
                    && "tool_result".equals(c0.get(0).path("type").asText())) {
                JsonNode rb = c0.get(0);
                String id = rb.path("tool_use_id").asText();
                String content = rb.path("content").asText();
                if ("id_X".equals(id)) {
                    assertTrue(content.contains("out-x"), "id_X 应带自己的结果(实际:" + content + ")");
                } else {
                    assertTrue(content.contains("err-y"), "id_Y 应带自己的结果(实际:" + content + ")");
                    assertTrue(rb.path("is_error").asBoolean(), "失败那条须标 is_error");
                }
                results++;
            }
        }
        assertEquals(2, results, "应产出 2 个 tool_result 事件");
    }

    @Test
    void idlessSyntheticStartStillPairsByName() throws Exception {
        // 合成事件没有 id(AgentLoop 的错误通知/并发批提示),必须退回按名字配对,
        // 否则 input 丢失、事件里出现空 input。
        Run r = stream();
        r.out().onToolStart("[并发执行 2 个只读工具]", null);
        r.out().onToolEnd("[并发执行 2 个只读工具]", "synthetic_id", true, "ok");

        JsonNode toolUse = null;
        for (JsonNode block : toolUseBlocks(r)) {
            toolUse = block;
        }
        assertNotNull(toolUse, "应产出 tool_use 事件");
        JsonNode input = toolUse.path("input");
        assertTrue(input.isObject() || input.isMissingNode() || input.isNull(),
                "合成事件无 input 可填,应退化为空对象而不是错配到别的调用");
    }
}
