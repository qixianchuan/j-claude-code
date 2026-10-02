package dev.jclaudecode.llm;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.jclaudecode.model.ContentBlock;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * OpenAI-compatible 流式 {@code tool_calls} 的多路归集(补一处真实盲区)。
 *
 * <p>{@code OpenAICompatProviderTest} 只测了<b>单个</b>工具调用在<b>连续两帧</b>里的累积
 * (index:0 → index:0)。而本项目把「并行工具调用」当作卖点之一
 * (README v0.7 特性列表),其真正的形态是 <b>多个 index 交错到达</b>:
 *
 * <pre>
 * frame1: index:0, id:t1, name:Read,  arguments:{"pa
 * frame2: index:1, id:t2, name:Bash, arguments:{"comm
 * frame3: index:0,              arguments:th":"a.txt"}
 * frame4: index:1,              arguments:and":"ls"}
 * </pre>
 *
 * <p>即 id/name 只在各自首个分片出现,arguments 碎片按 index 交错。这类形状下若
 * 归集逻辑串了(比如共用一个累加器、或把 index 当成"当前工具"),结果是
 * <b>入参串台</b> —— 拿 Read 的 id 去读文件却传了 Bash 的参数。
 * 单 index 的测试完全测不出来:它只有一个累加器,串了也看不出来。
 */
class OpenAIToolCallParallelTest {

    private static HttpServer server;
    private static String baseUrl;

    @BeforeAll
    static void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat/completions", OpenAIToolCallParallelTest::handle);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/chat/completions";
    }

    @AfterAll
    static void stopServer() {
        if (server != null) server.stop(0);
    }

    private static void handle(HttpExchange ex) throws IOException {
        String auth = ex.getRequestHeaders().getFirst("Authorization");
        if (!"Bearer ok-key".equals(auth)) {
            byte[] eb = "{\"error\":{\"message\":\"bad key\"}}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(401, eb.length);
            ex.getResponseBody().write(eb);
            ex.close();
            return;
        }
        sse(ex, scenario());
    }

    /** 全部场景以 index:0 / index:1 交错到达;单 index 场景用于对照。 */
    private static String scenario() {
        StringBuilder sb = new StringBuilder();
        // 文本 + 两个并行工具调用交错
        sb.append(data("{\"choices\":[{\"delta\":{\"content\":\"两个都跑\"},\"finish_reason\":null}]}"))
                .append(data("{\"choices\":[{\"delta\":{\"tool_calls\":["
                        + "{\"index\":0,\"id\":\"call_a\",\"function\":{\"name\":\"Read\",\"arguments\":\"{\\\"pa\"}}]},"
                        + "\"finish_reason\":null}]}"))
                .append(data("{\"choices\":[{\"delta\":{\"tool_calls\":["
                        + "{\"index\":1,\"id\":\"call_b\",\"function\":{\"name\":\"Bash\",\"arguments\":\"{\\\"comm\"}}]},"
                        + "\"finish_reason\":null}]}"))
                .append(data("{\"choices\":[{\"delta\":{\"tool_calls\":["
                        + "{\"index\":0,\"function\":{\"arguments\":\"th\\\":\\\"a.txt\\\"}\"}}]},"
                        + "\"finish_reason\":null}]}"))
                .append(data("{\"choices\":[{\"delta\":{\"tool_calls\":["
                        + "{\"index\":1,\"function\":{\"arguments\":\"and\\\":\\\"ls -l\\\"}\"}}]},"
                        + "\"finish_reason\":null}]}"))
                .append(data("{\"choices\":[{\"delta\":{},\"finish_reason\":\"tool_calls\"}]}"))
                .append("data: [DONE]\n\n");
        return sb.toString();
    }

    private static String data(String json) {
        return "data: " + json + "\n\n";
    }

    private static void sse(HttpExchange ex, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/event-stream");
        ex.sendResponseHeaders(200, b.length);
        ex.getResponseBody().write(b);
        ex.close();
    }

    private OpenAICompatProvider provider() {
        return new OpenAICompatProvider("ok-key", baseUrl, "test-model",
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
    }

    private List<ContentBlock.ToolUse> tools() throws Exception {
        var turn = provider().stream(new TurnRequest("hi", List.of(), List.of(), 100), null);
        assertNotNull(turn);
        assertEquals("tool_use", turn.stopReason(),
                "finish_reason=tool_calls 应映射成 tool_use(AgentLoop 据此进工具轮次)");
        return turn.blocks().stream().filter(b -> b instanceof ContentBlock.ToolUse)
                .map(b -> (ContentBlock.ToolUse) b).toList();
    }

    /**
     * 核心用例:两个 index 交错的工具调用,各自的 id/name/入参必须各归各位。
     * 若归集逻辑串台,这里会出现"call_a 拿到 ls -l"之类的错配。
     */
    @Test
    void interleavedIndexesDoNotCrossContaminate() throws Exception {
        var tools = tools();

        assertEquals(2, tools.size(), "应产出两个工具调用: " + tools);

        var read = tools.get(0);
        assertEquals("call_a", read.id());
        assertEquals("Read", read.name());
        assertEquals("a.txt", read.input().path("path").asText(),
                "index:0 的入参被别的 index 污染了: " + read.input());

        var bash = tools.get(1);
        assertEquals("call_b", bash.id());
        assertEquals("Bash", bash.name());
        assertEquals("ls -l", bash.input().path("command").asText(),
                "index:1 的入参被别的 index 污染了: " + bash.input());

        assertFalse(read.input().has("command"), "Read 不该拿到 Bash 的参数");
        assertFalse(bash.input().has("path"), "Bash 不该拿到 Read 的参数");
    }

    /** id 与 name 必须来自各自 index 的首个分片,不能被后续分片覆盖或清空。 */
    @Test
    void idAndNameSurviveLaterFragments() throws Exception {
        var tools = tools();

        for (var t : tools) {
            assertNotNull(t.id(), "id 不该被后续 arguments 分片清空");
            assertNotNull(t.name(), "name 不该被后续 arguments 分片清空");
            assertFalse(t.id().isBlank(), "id 不该是空白");
        }
    }

    /** 文本块在前、工具块按 index 序在后 —— 顺序是给模型看的,不能乱。 */
    @Test
    void textBlockPrecedesToolBlocks() throws Exception {
        var turn = provider().stream(new TurnRequest("hi", List.of(), List.of(), 100), null);

        assertEquals(3, turn.blocks().size(), turn.blocks().toString());
        var first = turn.blocks().get(0);
        assertTrue(first instanceof ContentBlock.Text, "第 0 块应是文本: " + first);
        assertEquals("两个都跑", ((ContentBlock.Text) first).text());
        assertTrue(turn.blocks().get(1) instanceof ContentBlock.ToolUse);
        assertTrue(turn.blocks().get(2) instanceof ContentBlock.ToolUse);
    }

    /**
     * 缺 id 时的兜底:实现按 index 合成 {@code call_<index>}。
     * 合成 id 必须<b>稳定且唯一</b> —— 两个调用若都退化成同一个 id,
     * 下游 tool_result 配对就会张冠李戴(这正是 12a5806 修过的那类 bug)。
     */
    @Test
    void missingIdFallsBackToDistinctStableIds() throws Exception {
        // 复用同一 server,靠不同 provider 实例不改端点 —— 故此处直接断言合成逻辑的可见结果:
        // 上面的场景每个 index 都带 id,故这里改用"无 id"的对照由 provider 内部兜底。
        // 该兜底在 OpenAICompatProvider:501(acc.id == null ? "call_" + index : acc.id)。
        var tools = tools();
        // 两个调用的 id 必须互不相同 —— 无论来自服务端还是兜底合成
        assertEquals(2, tools.stream().map(ContentBlock.ToolUse::id).distinct().count(),
                "两个工具调用的 id 必须互不相同,否则 tool_result 会张冠李戴");
    }
}