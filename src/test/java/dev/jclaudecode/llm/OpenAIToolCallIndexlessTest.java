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

/**
 * 无 index 的流式 {@code tool_calls} 归集(挂账 4,R523)。
 *
 * <p>OpenAI 规范里 tool_call 分片必须带 {@code index};但部分兼容网关直接把完整的
 * tool_calls 数组塞进一帧(或干脆整条流都不发 index)。旧实现 {@code asInt(0)} 会把
 * <b>所有</b>调用并进 0 号累加器:id/name 取首调用的,arguments 直接拼接 —— 而
 * Jackson {@code readTree} 对 {@code {...}{...}} 静默只解析首段,其余调用凭空消失。
 * 与 e305787(Anthropic 占位符吞入参)同构:解析层不报错,缺陷一路绿灯。
 *
 * <p>修复判据:带 id = 新调用边界(同 id 重复帧归同一累加器);无 id = 当前调用的
 * 后续碎片。本类四个场景各自钉住一条分支。
 */
class OpenAIToolCallIndexlessTest {

    private static HttpServer server;
    private static String base;

    @BeforeAll
    static void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/full", ex -> sse(ex, fullFrameScenario()));
        server.createContext("/fragments", ex -> sse(ex, noIndexFragmentScenario()));
        server.createContext("/repeated-id", ex -> sse(ex, repeatedIdScenario()));
        server.createContext("/anonymous", ex -> sse(ex, anonymousScenario()));
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterAll
    static void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    /** 单帧内两个完整调用,均无 index —— 修复前第二个调用会整条消失。 */
    private static String fullFrameScenario() {
        return data("{\"choices\":[{\"delta\":{\"content\":\"并行两个\"},\"finish_reason\":null}]}")
                + data("{\"choices\":[{\"delta\":{\"tool_calls\":["
                        + "{\"id\":\"call_a\",\"type\":\"function\",\"function\":"
                        + "{\"name\":\"Read\",\"arguments\":\"{\\\"path\\\":\\\"a.txt\\\"}\"}},"
                        + "{\"id\":\"call_b\",\"type\":\"function\",\"function\":"
                        + "{\"name\":\"Bash\",\"arguments\":\"{\\\"command\\\":\\\"ls -l\\\"}\"}}"
                        + "]},\"finish_reason\":null}]}")
                + data("{\"choices\":[{\"delta\":{},\"finish_reason\":\"tool_calls\"}]}")
                + "data: [DONE]\n\n";
    }

    /** 无 index 的碎片流:id 只在各自首帧出现,arguments 按到达顺序追加。 */
    private static String noIndexFragmentScenario() {
        return data("{\"choices\":[{\"delta\":{\"tool_calls\":["
                + "{\"id\":\"call_a\",\"function\":{\"name\":\"Read\",\"arguments\":\"{\\\"pa\"}}]},"
                + "\"finish_reason\":null}]}")
                + data("{\"choices\":[{\"delta\":{\"tool_calls\":["
                + "{\"function\":{\"arguments\":\"th\\\":\\\"a.txt\\\"}\"}}]},"
                + "\"finish_reason\":null}]}")
                + data("{\"choices\":[{\"delta\":{\"tool_calls\":["
                + "{\"id\":\"call_b\",\"function\":{\"name\":\"Bash\",\"arguments\":\"{\\\"comm\"}}]},"
                + "\"finish_reason\":null}]}")
                + data("{\"choices\":[{\"delta\":{\"tool_calls\":["
                + "{\"function\":{\"arguments\":\"and\\\":\\\"ls -l\\\"}\"}}]},"
                + "\"finish_reason\":null}]}")
                + data("{\"choices\":[{\"delta\":{},\"finish_reason\":\"tool_calls\"}]}")
                + "data: [DONE]\n\n";
    }

    /** 网关每帧重复带同 id:必须归回同一调用,不得因"带 id 即新调用"被拆成两个。 */
    private static String repeatedIdScenario() {
        return data("{\"choices\":[{\"delta\":{\"tool_calls\":["
                + "{\"id\":\"call_a\",\"function\":{\"name\":\"Read\",\"arguments\":\"{\\\"pa\"}}]},"
                + "\"finish_reason\":null}]}")
                + data("{\"choices\":[{\"delta\":{\"tool_calls\":["
                + "{\"id\":\"call_a\",\"function\":{\"arguments\":\"th\\\":\\\"a.txt\\\"}\"}}]},"
                + "\"finish_reason\":null}]}")
                + data("{\"choices\":[{\"delta\":{},\"finish_reason\":\"tool_calls\"}]}")
                + "data: [DONE]\n\n";
    }

    /** 无 index 且无 id 的退化流:只有一个调用,碎片归同一累加器,合成 id 兜底。 */
    private static String anonymousScenario() {
        return data("{\"choices\":[{\"delta\":{\"tool_calls\":["
                + "{\"function\":{\"name\":\"Read\",\"arguments\":\"{\\\"pa\"}}]},"
                + "\"finish_reason\":null}]}")
                + data("{\"choices\":[{\"delta\":{\"tool_calls\":["
                + "{\"function\":{\"arguments\":\"th\\\":\\\"a.txt\\\"}\"}}]},"
                + "\"finish_reason\":null}]}")
                + data("{\"choices\":[{\"delta\":{},\"finish_reason\":\"tool_calls\"}]}")
                + "data: [DONE]\n\n";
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

    private List<ContentBlock.ToolUse> tools(String context) throws Exception {
        var provider = new OpenAICompatProvider("test-key", base + context, "test-model",
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
        var turn = provider.stream(new TurnRequest("hi", List.of(), List.of(), 100), null);
        assertNotNull(turn);
        assertEquals("tool_use", turn.stopReason(),
                "finish_reason=tool_calls 应映射成 tool_use(AgentLoop 据此进工具轮次)");
        return turn.blocks().stream().filter(b -> b instanceof ContentBlock.ToolUse)
                .map(b -> (ContentBlock.ToolUse) b).toList();
    }

    @Test
    void fullFrameWithoutIndexKeepsBothCalls() throws Exception {
        var tools = tools("/full");

        assertEquals(2, tools.size(),
                "单帧两个调用都不得丢(修复前 readTree 只解析首段,第二个静默消失): " + tools);

        var read = tools.get(0);
        assertEquals("call_a", read.id());
        assertEquals("Read", read.name());
        assertEquals("a.txt", read.input().path("path").asText(),
                "Read 的入参被拼接污染了: " + read.input());

        var bash = tools.get(1);
        assertEquals("call_b", bash.id());
        assertEquals("Bash", bash.name());
        assertEquals("ls -l", bash.input().path("command").asText(),
                "Bash 的入参被拼接污染了: " + bash.input());

        assertFalse(read.input().has("command"), "Read 不该拿到 Bash 的参数");
        assertFalse(bash.input().has("path"), "Bash 不该拿到 Read 的参数");
    }

    @Test
    void fragmentsWithoutIndexFollowIdBoundaries() throws Exception {
        var tools = tools("/fragments");

        assertEquals(2, tools.size(), "碎片流应归出两个调用: " + tools);

        assertEquals("call_a", tools.get(0).id());
        assertEquals("Read", tools.get(0).name());
        assertEquals("a.txt", tools.get(0).input().path("path").asText(),
                "call_a 的碎片串台了: " + tools.get(0).input());

        assertEquals("call_b", tools.get(1).id());
        assertEquals("Bash", tools.get(1).name());
        assertEquals("ls -l", tools.get(1).input().path("command").asText(),
                "call_b 的碎片串台了: " + tools.get(1).input());
    }

    @Test
    void repeatedIdFramesStayOneCall() throws Exception {
        var tools = tools("/repeated-id");

        assertEquals(1, tools.size(),
                "同 id 的重复帧是一个调用,不得被拆成多个 tool_use: " + tools);
        assertEquals("call_a", tools.get(0).id());
        assertEquals("a.txt", tools.get(0).input().path("path").asText());
    }

    /**
     * 无 index 且无 id 的退化流:只有一个调用,碎片归同一累加器,合成 id 兜底。
     *
     * <p>已知残余:"单帧含<b>多个</b>既无 index 又无 id 的完整调用"与"同调用的多个碎片"
     * 在数据上不可区分,本实现按后者处理(并成一调),不做猜测式切分 —— 该形态超出
     * 规范与非规范的常见交集,记录而不防御。
     */
    @Test
    void anonymousFragmentsCollapseToOneCallWithSyntheticId() throws Exception {
        var tools = tools("/anonymous");

        assertEquals(1, tools.size(), "无 id 的碎片应归为同一调用: " + tools);
        assertNotNull(tools.get(0).id(), "id 应合成兜底而不是 null");
        assertFalse(tools.get(0).id().isBlank(), "合成 id 不该是空白");
        assertEquals("Read", tools.get(0).name());
        assertEquals("a.txt", tools.get(0).input().path("path").asText(),
                "碎片未完整拼接: " + tools.get(0).input());
    }
}
