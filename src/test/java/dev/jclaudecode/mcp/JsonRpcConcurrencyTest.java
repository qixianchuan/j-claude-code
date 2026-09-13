package dev.jclaudecode.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 审查 §2.7(round 489):并行调用下 {@code JsonRpcClient} 不得串包。
 *
 * <p><b>要守的能力</b>:{@code AgentLoop} 会把一批只读工具放进虚拟线程池并行执行,
 * 而 MCP 的 prompt 工具是 {@code readOnly=true} —— 一轮里出现两个 MCP 工具调用时,
 * 两个线程会同时进 {@code JsonRpcClient.call}。一条通道上"发送 + 读到自己的响应"
 * 必须是原子的,否则请求互相覆盖、响应错位。
 *
 * <p><b>为什么用"配对传输"当探针</b>:真实 {@code HttpTransport} 对这种错序是
 * <b>静默丢弃</b>(其注释自陈),不会报错。本探针把"连续两次 send"记成一次违规,
 * 让静默失效变成可断言的红。
 */
class JsonRpcConcurrencyTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 要求严格 send→receiveLine 配对的传输;记录违规次数,并把请求方法名回显到结果里。 */
    static final class PairingTransport implements Transport {
        private String lastSent;
        private boolean awaitingReceive;
        final AtomicInteger violations = new AtomicInteger();

        @Override
        public synchronized void send(String jsonLine) {
            if (awaitingReceive) {
                violations.incrementAndGet(); // 上一条还没读就被下一条覆盖
            }
            lastSent = jsonLine;
            awaitingReceive = true;
        }

        @Override
        public synchronized String receiveLine() {
            awaitingReceive = false;
            // 必须回显真实的请求 id 与 method:写死 id 会让 JsonRpcClient 永远等不到
            // 匹配响应而挂死(本探针第一版就是这个 bug)
            String method = "?";
            String id = "0";
            try {
                JsonNode node = MAPPER.readTree(lastSent);
                method = node.path("method").asText("?");
                id = node.path("id").asText("0");
            } catch (IOException ignored) {
                // 探针只用自己构造的合法 JSON
            }
            return "{\"jsonrpc\":\"2.0\",\"id\":" + id
                    + ",\"result\":{\"method\":\"" + method + "\"}}";
        }

        @Override
        public void close() {
            // 无资源
        }
    }

    @Test
    void concurrentCallsDoNotInterleave() throws Exception {
        PairingTransport transport = new PairingTransport();
        JsonRpcClient client = new JsonRpcClient(transport);
        int threads = 8;

        // 用 assertTimeoutPreemptively 兜住:缺陷形态是"某个调用永远等不到自己的响应",
        // 不设上限的话用例会挂死到 CI 超时 —— 挂死虽然也算失败,但既慢又看不出原因。
        assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
            List<String> seen = new ArrayList<>();
            try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
                List<Future<String>> futures = new ArrayList<>();
                for (int i = 0; i < threads; i++) {
                    String method = "m" + i;
                    futures.add(pool.submit(() -> {
                        JsonNode result = client.call(method, null);
                        return result.path("method").asText("");
                    }));
                }
                for (Future<String> future : futures) {
                    seen.add(future.get());
                }
            }

            assertEquals(0, transport.violations.get(),
                    "并发下出现了未配对的连续 send:请求会互相覆盖");
            for (int i = 0; i < threads; i++) {
                assertTrue(seen.contains("m" + i),
                        "每个调用都必须拿回自己的响应,实际收到: " + seen);
            }
        });
    }

    @Test
    void sequentialCallsStillWork() throws Exception {
        // 反向断言:加锁没有破坏原本的串行语义(防止"为了并发而并发"改坏主路径)
        PairingTransport transport = new PairingTransport();
        JsonRpcClient client = new JsonRpcClient(transport);

        assertEquals("a", client.call("a", null).path("method").asText());
        assertEquals("b", client.call("b", null).path("method").asText());
        assertEquals(0, transport.violations.get());
    }

    @Test
    void transportWithoutPairingSupportWouldFail() {
        // 探针自检:证明 PairingTransport 真的能抓到错序(否则上面的断言是恒绿的)
        PairingTransport transport = new PairingTransport();
        transport.send("{\"method\":\"x\"}");
        transport.send("{\"method\":\"y\"}");
        assertEquals(1, transport.violations.get());
        assertThrows(RuntimeException.class, () -> new PairingTransport().receiveLine());
    }
}
