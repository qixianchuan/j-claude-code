package dev.jclaudecode.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * MCP push consumption test (round 41 / notes/42):
 * drainPush() consumes server-initiated pushes before each RPC.
 * Notification/request both processed; empty queue is a no-op.
 *
 * <p>round 42 修复后新增(均针对真实 {@link HttpTransport} + 本地内置 HttpServer):
 * <ol>
 *   <li>有界推送队列背压:server 高频 push、消费者慢取 → 序列连续、无 OOM;</li>
 *   <li>close() 后 GET 守护线程 5s 内退出;</li>
 *   <li>GET 流 405 降级为终态:多次 send/receive 只发一次 GET。</li>
 * </ol>
 */
class McpPushConsumeTest {

    /** 推送总量:大于队列容量 256,迫使生产者阻塞在 put() 上验证背压。 */
    private static final int PUSH_TOTAL = 320;
    /** 背压用例要消费的消息数。 */
    private static final int CONSUME_TARGET = 300;

    @Test
    void drainPushConsumesBeforeRpc() throws Exception {
        var responses = new java.util.ArrayDeque<String>();
        responses.add("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-03-26\",\"capabilities\":{},\"serverInfo\":{\"name\":\"fake\",\"version\":\"1.0\"}}}");
        responses.add("{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[]}}");
        responses.add("{\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"pong\"}]}}");

        var pushQueue = new java.util.ArrayDeque<String>();
        pushQueue.offer("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/updated\",\"params\":{}}");
        pushQueue.offer("{\"jsonrpc\":\"2.0\",\"id\":999,\"method\":\"tools/call\",\"params\":{}}");

        FakeTransport transport = new FakeTransport(responses, pushQueue);
        McpClient client = McpClient.connect(transport, "test");
        String result = client.callTool("echo", JsonNodeFactory.instance.objectNode());
        assertEquals("pong", result);
        assertTrue(transport.pushQueue.isEmpty(), "pushQueue should be drained");
        client.close();
    }

    @Test
    void drainPushWarningIncludesMethodName() throws Exception {
        // notes/206 D2(round 269):server request 警告必须含 method 名——
        // 防止未来回退成不含 method 的笼统警告(server 侧无法感知 client 能力边界)
        var responses = new java.util.ArrayDeque<String>();
        responses.add("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-03-26\",\"capabilities\":{},\"serverInfo\":{\"name\":\"fake\",\"version\":\"1.0\"}}}");
        responses.add("{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[]}}");
        responses.add("{\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"pong\"}]}}");
        var pushQueue = new java.util.ArrayDeque<String>();
        pushQueue.offer("{\"jsonrpc\":\"2.0\",\"id\":999,\"method\":\"sampling/createMessage\",\"params\":{}}");

        var errOrig = System.err;
        var captured = new java.io.ByteArrayOutputStream();
        System.setErr(new java.io.PrintStream(captured, true, java.nio.charset.StandardCharsets.UTF_8));
        try {
            FakeTransport transport = new FakeTransport(responses, pushQueue);
            McpClient client = McpClient.connect(transport, "test");
            client.callTool("echo", JsonNodeFactory.instance.objectNode());
            client.close();
        } finally {
            System.setErr(errOrig);
        }
        String err = captured.toString(java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(err.contains("sampling/createMessage"), "警告应含 method 名: " + err);
        assertTrue(err.contains("未响应"), "应表明 request 未响应语义: " + err);
    }

    /**
     * 缺陷 2 回归:生产者(server push)灌满队列后继续灌,消费者慢速取。
     * 断言消费到的序列严格连续(0..299),整个过程在时限内完成(生产者不 OOM 不卡死)。
     */
    @Test
    void backpressureKeepsSequenceAndNoOom() {
        assertTimeoutPreemptively(Duration.ofSeconds(30), () -> {
            HttpServer server = startPushServer(PUSH_TOTAL, 1);
            try {
                HttpTransport t = new HttpTransport(url(server), Map.of());
                t.send(jsonReq(1));
                t.receiveLine(); // 探测 → NEW
                t.send(jsonReq(2));
                t.receiveLine(); // 此时惰性开 GET 下行流,server 开始推送

                List<Integer> got = new ArrayList<>();
                while (got.size() < CONSUME_TARGET) {
                    String msg = t.pollPush(); // 消费者慢速取:空则小睡
                    if (msg == null) {
                        Thread.sleep(5);
                    } else {
                        got.add(seqOf(msg));
                    }
                }
                // FIFO + 单一并发容器:消费到的 seq 必须是 0..299 严格连续,一条不丢不乱
                for (int i = 0; i < got.size(); i++) {
                    assertEquals(i, got.get(i), "第 " + i + " 条推送乱序/丢失");
                }
                t.close();
            } finally {
                server.stop(0);
            }
        });
    }

    /**
     * 缺陷 2 回归:close() 后 GET 守护线程必须在 5s 内退出
     * (close 关流 + interrupt,put() 阻塞中也能醒)。getThread 为私有字段,用反射断言;
     * 若日后重构字段名,此处会以反射失败的形式提醒同步调整。
     */
    @Test
    void closeStopsGetStreamThreadWithin5s() throws Exception {
        HttpServer server = startPushServer(0, 0); // GET 打开后不推任何数据、不关流
        try {
            HttpTransport t = new HttpTransport(url(server), Map.of());
            t.send(jsonReq(1));
            t.receiveLine();
            t.send(jsonReq(2));
            t.receiveLine(); // 开 GET 流,守护线程已起

            var field = HttpTransport.class.getDeclaredField("getThread");
            field.setAccessible(true);
            Thread daemon = (Thread) field.get(t);
            assertNotNull(daemon, "GET 守护线程应已创建");
            assertTrue(daemon.isAlive());

            t.close();
            long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
            while (daemon.isAlive() && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            assertFalse(daemon.isAlive(), "close() 后守护线程应在 5s 内退出");
        } finally {
            server.stop(0);
        }
    }

    /**
     * 缺陷 1 回归:GET 下行流 405 降级后,后续多轮 send/receive 不再重发 GET。
     * 修复前每轮 receiveLine 都会重新探测,300 轮发 299 次 GET;修复后只发一次。
     */
    @Test
    void getStream405DegradesToSingleGet() throws Exception {
        AtomicInteger getCount = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            try {
                if ("GET".equals(ex.getRequestMethod())) {
                    getCount.incrementAndGet();
                    ex.sendResponseHeaders(405, -1); // server 不支持 GET 下行流
                    ex.close();
                } else {
                    respondJson(ex, "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}");
                }
            } catch (IOException ignored) {
            }
        });
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
        try {
            HttpTransport t = new HttpTransport(url(server), Map.of());
            t.send(jsonReq(1));
            t.receiveLine(); // 探测 POST → NEW
            // 之后再触发三轮 maybeOpenGetStream:修复前会发 3 次 GET,修复后仅第 1 次
            for (int id = 2; id <= 4; id++) {
                t.send(jsonReq(id));
                t.receiveLine();
            }
            assertEquals(1, getCount.get(), "405 降级后不应再发 GET");
            t.close();
        } finally {
            server.stop(0);
        }
    }

    // ---------- 测试辅助 ----------

    /** 起一个本地 MCP 假 server:POST 回 200 JSON;GET 开 SSE 流推送 {@code total} 条 seq 消息后挂住。 */
    private static HttpServer startPushServer(int total, long delayMs) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            try {
                if ("GET".equals(ex.getRequestMethod())) {
                    ex.getResponseHeaders().set("Content-Type", "text/event-stream");
                    ex.sendResponseHeaders(200, 0); // 0 = 分块无限长,流保持打开
                    try (OutputStream out = ex.getResponseBody()) {
                        for (int i = 0; i < total; i++) {
                            out.write(("data: {\"seq\":" + i + "}\n\n").getBytes(StandardCharsets.UTF_8));
                            out.flush();
                            if (delayMs > 0) {
                                Thread.sleep(delayMs);
                            }
                        }
                        while (true) { // 推完挂住,流不主动结束;close() 断连后写失败退出
                            Thread.sleep(1000);
                        }
                    }
                } else {
                    respondJson(ex, "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}");
                }
            } catch (IOException | InterruptedException ignored) {
                // 客户端断开/被中断:退出 handler
            }
        });
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
        return server;
    }

    private static void respondJson(HttpExchange ex, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(200, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static String url(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/mcp";
    }

    private static String jsonReq(int id) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"ping\"}";
    }

    /** 从推送消息 {@code {"seq":N}} 里取 N(消息里只有 seq 一个数字字段,去非数字即可)。 */
    private static int seqOf(String msg) {
        return Integer.parseInt(msg.replaceAll("[^0-9]", ""));
    }

    private record FakeTransport(java.util.ArrayDeque<String> responses,
                                 java.util.ArrayDeque<String> pushQueue) implements dev.jclaudecode.mcp.Transport {
        public String pollPush() { return pushQueue.pollFirst(); }
        public void send(String jsonLine) {}
        public String receiveLine() { return responses.pollFirst(); }
        public void close() {}
    }
}
