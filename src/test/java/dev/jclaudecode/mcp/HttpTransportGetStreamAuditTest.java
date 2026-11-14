package dev.jclaudecode.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 批次 1 A 路:审查报告 §8 挂在 {@link HttpTransport} 上的核实与回归测试。
 *
 * <p>覆盖 8.1(GET 下行流构建步骤在 try 之外)、8.3(GET 下行流无空闲超时)、
 * 8.6(POST SSE 旁路消息从不入推送队列)、8.7(POST SSE 循环结束无 flush 兜底)。
 *
 * <p>这些用例在修复前应当<b>精确变红</b>(见各方法注释),修复后变绿 —— 即"能证明原缺陷的测试"。
 */
class HttpTransportGetStreamAuditTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String INIT = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}}";
    private static final String LIST = "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\",\"params\":{}}";

    // ---- 反射接缝:只为把 maybeOpenGetStream 的"异常契约"单独钉住,不碰生产可见性 ----
    private static void setField(Object target, String name, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static Object getField(Object target, String name) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    private static void openGetStream(HttpTransport t) throws Exception {
        Method m = HttpTransport.class.getDeclaredMethod("maybeOpenGetStream");
        m.setAccessible(true);
        m.invoke(t);
    }

    private static String urlOf(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/mcp";
    }

    private static void respond(HttpExchange ex, int status, String contentType, byte[] body) throws IOException {
        if (contentType != null) {
            ex.getResponseHeaders().set("Content-Type", contentType);
        }
        ex.sendResponseHeaders(status, body == null ? -1 : body.length);
        if (body != null) {
            try (OutputStream os = ex.getResponseBody()) {
                os.write(body);
            }
        } else {
            ex.close();
        }
    }

    /** 8.1:injectAuth 抛 IOException 时,构建步骤在 try 外 → 异常逃逸、终态未置位。 */
    @Test
    void getStreamAuthFailureDegradesSilentlyInsteadOfEscaping() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> respond(ex, 200, null, null));
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
            // 无 token 的 tokenManager:getBearerToken() 不触网即抛 IOException(见 OAuthTokenManager.refreshToken)
            HttpTransport t = new HttpTransport(url, Map.of(), new OAuthTokenManager(url, "cid"));
            setField(t, "mode", HttpTransport.Mode.NEW);
            // 缺陷态:m.invoke 抛出 InvocationTargetException(cause=IOException) → 本断言红
            assertDoesNotThrow(() -> openGetStream(t),
                    "injectAuth 的 IOException 必须按既有降级语义吞掉(下行流是增强,不能破坏 POST 往返)");
            // 同时防"零命中式假绿":只有真正走到构建失败并降级,终态才会置位
            assertTrue((boolean) getField(t, "getStreamUnavailable"),
                    "降级必须置终态,否则每轮请求都会重试并再次抛异常");
            t.close();
        } finally {
            server.stop(0);
        }
    }

    /** 8.1:headers 含非法字符时 IllegalArgumentException 逃逸,且终态未置位。 */
    @Test
    void getStreamIllegalHeaderDegradesInsteadOfThrowingUnchecked() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> respond(ex, 200, null, null));
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
            HttpTransport t = new HttpTransport(url, Map.of("X-Bad", "bad\nvalue"));
            setField(t, "mode", HttpTransport.Mode.NEW);
            // 缺陷态:HttpRequest.Builder.header 抛 IllegalArgumentException(未检查)→ 逃逸 → 红
            assertDoesNotThrow(() -> openGetStream(t),
                    "IllegalArgumentException 不得穿透 receiveLine 只声明 IOException 的契约");
            assertTrue((boolean) getField(t, "getStreamUnavailable"),
                    "非法头同样要按既有降级语义置终态");
            t.close();
        } finally {
            server.stop(0);
        }
    }

    /** 8.3:网关发完响应头就卡住不断流时,drainGetStream 永久阻塞、finally 不执行。 */
    @Test
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void getStreamIdleTimeoutReleasesThreadAndMarksUnavailable() throws Exception {
        String prev = System.getProperty("jcc.api.idle.timeout.ms");
        System.setProperty("jcc.api.idle.timeout.ms", "300");
        CountDownLatch release = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/mcp", ex -> {
            if ("GET".equals(ex.getRequestMethod())) {
                // 只给响应头,之后一个字节都不写、也不关流(模拟网关卡在中途)
                ex.getResponseHeaders().set("Content-Type", "text/event-stream");
                ex.sendResponseHeaders(200, 0);
                ex.getResponseBody().flush();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                ex.close();
                return;
            }
            JsonNode req = MAPPER.readTree(ex.getRequestBody().readAllBytes());
            byte[] body = ("{\"jsonrpc\":\"2.0\",\"id\":" + req.path("id").asInt() + ",\"result\":{}}")
                    .getBytes(StandardCharsets.UTF_8);
            respond(ex, 200, "application/json", body);
        });
        server.start();
        HttpTransport t = null;
        try {
            t = new HttpTransport(urlOf(server), Map.of());
            t.send(INIT);
            t.receiveLine(); // probeAndSend → mode=NEW
            t.send(LIST);
            t.receiveLine(); // 触发 maybeOpenGetStream 开 GET 下行流

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
            boolean marked = false;
            while (System.nanoTime() < deadline) {
                if ((boolean) getField(t, "getStreamUnavailable")) {
                    marked = true;
                    break;
                }
                Thread.sleep(50);
            }
            // 缺陷态:readLine 永久阻塞 → finally 不执行 → 标志恒 false → 红
            assertTrue(marked,
                    "网关卡住不断流时,空闲看门狗必须关流让 finally 执行并置终态");
        } finally {
            release.countDown();
            if (t != null) {
                t.close();
            }
            server.stop(0);
            if (prev == null) {
                System.clearProperty("jcc.api.idle.timeout.ms");
            } else {
                System.setProperty("jcc.api.idle.timeout.ms", prev);
            }
        }
    }

    /** 8.6:纯 POST 模式下,POST SSE 里的 tools/list_changed 必须入推送队列。 */
    @Test
    void postSseSidebandNotificationIsQueuedWhenNoGetStream() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/mcp", ex -> {
            if ("GET".equals(ex.getRequestMethod())) {
                respond(ex, 405, null, null); // 纯 POST 模式:GET 下行流被拒绝
                return;
            }
            JsonNode req = MAPPER.readTree(ex.getRequestBody().readAllBytes());
            int id = req.path("id").asInt();
            if ("initialize".equals(req.path("method").asText())) {
                respond(ex, 200, "application/json",
                        ("{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":{}}").getBytes(StandardCharsets.UTF_8));
                return;
            }
            String resp = "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":{}}";
            String note = "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/tools/list_changed\"}";
            String sse = "event: message\ndata: " + note + "\n\n"
                    + "event: message\ndata: " + resp + "\n\n";
            respond(ex, 200, "text/event-stream", sse.getBytes(StandardCharsets.UTF_8));
        });
        server.start();
        HttpTransport t = null;
        try {
            t = new HttpTransport(urlOf(server), Map.of());
            t.send(INIT);
            t.receiveLine();
            t.send(LIST);
            String result = t.receiveLine();
            assertTrue(result.contains("\"id\":2"), "主 response 仍须按 id 匹配返回: " + result);

            // 缺陷态:旁路通知被直接丢弃 → pollPush()==null → 红
            String push = t.pollPush();
            assertNotNull(push, "纯 POST 模式下,POST SSE 里的 tools/list_changed 必须入推送队列");
            assertTrue(push.contains("tools/list_changed"), push);
        } finally {
            if (t != null) {
                t.close();
            }
            server.stop(0);
        }
    }

    /** 8.7:单帧响应体末尾既无空行也无换行时,最后一帧必须靠 flush() 兜底产出。 */
    @Test
    void postSseSingleFrameWithoutTrailingNewlineIsNotLost() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/mcp", ex -> {
            if ("GET".equals(ex.getRequestMethod())) {
                respond(ex, 405, null, null);
                return;
            }
            JsonNode req = MAPPER.readTree(ex.getRequestBody().readAllBytes());
            int id = req.path("id").asInt();
            if ("initialize".equals(req.path("method").asText())) {
                respond(ex, 200, "application/json",
                        ("{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":{}}").getBytes(StandardCharsets.UTF_8));
                return;
            }
            // 关键:单帧直接 EOF —— 末尾既无空行也无换行,split(-1) 得不到收尾空串
            String resp = "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":{}}";
            String sse = "event: message\ndata: " + resp;
            respond(ex, 200, "text/event-stream", sse.getBytes(StandardCharsets.UTF_8));
        });
        server.start();
        HttpTransport t = null;
        try {
            t = new HttpTransport(urlOf(server), Map.of());
            t.send(INIT);
            t.receiveLine();
            t.send(LIST);
            // 缺陷态:parser 里压着半帧,循环结束没有 flush → 抛 "SSE 流中未找到 id=2 的 response" → 红
            String result = t.receiveLine();
            assertTrue(result.contains("\"id\":2"), "流尾残帧必须被冲刷出来: " + result);
        } finally {
            if (t != null) {
                t.close();
            }
            server.stop(0);
        }
    }
}
