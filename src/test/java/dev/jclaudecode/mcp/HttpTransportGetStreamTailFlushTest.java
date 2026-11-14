package dev.jclaudecode.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 批次 2 A 路 F1:GET 下行流 {@code drainGetStream} 的流尾半帧冲刷,必须覆盖<b>全部</b>收尾出口。
 *
 * <p>缺陷:{@code getParser.flush()} 只写在 try 内 while 循环之后,于是 {@code readLine()} 返回
 * {@code null}(正常 EOF)时能冲刷,但 {@code readLine()} 抛 {@link IOException}(IdleGuard 空闲超时
 * 关流 / {@code close()} 关流 / 网络中断)时进 {@code catch (IOException)} → {@code finally},
 * 冲刷被整段跳过,最后一条不带结尾空行的推送(如 {@code notifications/tools/list_changed})
 * 永久滞留在解析器里,{@code pollPush()} 收不到。
 *
 * <p>三条用例共用同一条"不带结尾空行的半帧":{@code eofExit} 是修复前就绿的基线对照,
 * {@code idleTimeoutExit} 与 {@code closeExit} 在修复前<b>精确变红</b>(收不到半帧),修复后转绿。
 *
 * <p>为什么先发一条完整"哨兵"事件:它入队即证明守护线程已进入读循环;再反射读
 * {@code getParser.hasPartialFrame()} 确认半帧确实压在解析器里,才触发收尾出口 —— 否则
 * "出口先到、半帧还没读进来"会让用例变成零命中式假红/假绿。
 */
@ResourceLock(Resources.SYSTEM_PROPERTIES)
class HttpTransportGetStreamTailFlushTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String INIT = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}}";
    private static final String LIST = "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\",\"params\":{}}";
    private static final String SENTINEL = "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/sentinel\"}";
    private static final String HALF = "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/tools/list_changed\"}";
    /** 空闲看门狗接缝:与 Timeouts.idleMillis() 的系统属性接缝同款。 */
    private static final String PROP = "jcc.api.idle.timeout.ms";

    private String prevProp;

    @BeforeEach
    void saveProp() {
        prevProp = System.getProperty(PROP);
    }

    @AfterEach
    void restoreProp() {
        if (prevProp == null) {
            System.clearProperty(PROP);
        } else {
            System.setProperty(PROP, prevProp);
        }
    }

    /** 8.3 同款本地 server:GET 只给响应头后持续推 SSE;POST 回一行 JSON-RPC 驱动探测。 */
    private static HttpServer startServer(ExecutorService pool, CountDownLatch release) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(pool);
        server.createContext("/mcp", ex -> {
            if ("GET".equals(ex.getRequestMethod())) {
                ex.getResponseHeaders().set("Content-Type", "text/event-stream");
                ex.sendResponseHeaders(200, 0); // chunked:响应头先回,body 持续开着
                OutputStream os = ex.getResponseBody();
                // 一条完整事件(哨兵)+ 一条不带结尾空行的半帧:只有 flush() 能产出后者
                String sse = "event: message\ndata: " + SENTINEL + "\n\n"
                        + "event: message\ndata: " + HALF + "\n";
                os.write(sse.getBytes(StandardCharsets.UTF_8));
                os.flush();
                try {
                    release.await(15, TimeUnit.SECONDS); // 由用例决定何时收尾(eof / close),或等看门狗
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                try {
                    os.close();
                } catch (IOException ignored) {
                    // 收尾路径上关流失败无法补救
                }
                ex.close();
                return;
            }
            respondJson(ex);
        });
        server.start();
        return server;
    }

    private static void respondJson(HttpExchange ex) throws IOException {
        JsonNode req = MAPPER.readTree(ex.getRequestBody().readAllBytes());
        byte[] body = ("{\"jsonrpc\":\"2.0\",\"id\":" + req.path("id").asInt() + ",\"result\":{}}")
                .getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(200, body.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(body);
        }
    }

    private static String urlOf(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/mcp";
    }

    /** 正常 send/receive 驱动:首个请求探测为 NEW,第二个请求触发 maybeOpenGetStream 开 GET 下行流。 */
    private static HttpTransport openStream(HttpServer server) throws Exception {
        HttpTransport t = new HttpTransport(urlOf(server), Map.of());
        t.send(INIT);
        t.receiveLine();
        t.send(LIST);
        t.receiveLine();
        return t;
    }

    private static String awaitPush(HttpTransport t, long timeoutMs) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (System.nanoTime() < deadline) {
            String p = t.pollPush();
            if (p != null) {
                return p;
            }
            Thread.sleep(20);
        }
        return null;
    }

    /** 反射读守护线程用的解析器,确认半帧确实已被读入(等待收尾冲刷)。 */
    private static boolean awaitHalfBuffered(HttpTransport t, long timeoutMs) throws Exception {
        Field f = HttpTransport.class.getDeclaredField("getParser");
        f.setAccessible(true);
        SseFrameParser parser = (SseFrameParser) f.get(t);
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (System.nanoTime() < deadline) {
            if (parser.hasPartialFrame()) {
                return true;
            }
            Thread.sleep(10);
        }
        return parser.hasPartialFrame();
    }

    /** getStreamUnavailable 是 volatile:守护线程 finally 置位,轮询它即可可靠等到收尾完成。 */
    private static boolean awaitDead(HttpTransport t, long timeoutMs) throws Exception {
        Field f = HttpTransport.class.getDeclaredField("getStreamUnavailable");
        f.setAccessible(true);
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (System.nanoTime() < deadline) {
            if (f.getBoolean(t)) {
                return true;
            }
            Thread.sleep(20);
        }
        return f.getBoolean(t);
    }

    private static void awaitSentinel(HttpTransport t) throws InterruptedException {
        String first = awaitPush(t, 4000);
        assertNotNull(first, "应先收到完整事件(哨兵),证明守护线程已进读循环");
        assertTrue(first.contains("notifications/sentinel"), first);
    }

    private static void assertTailFrame(HttpTransport t) throws InterruptedException {
        String tail = awaitPush(t, 2500);
        assertNotNull(tail, "收尾出口必须冲刷流尾半帧,否则 tools/list_changed 永久丢失");
        assertTrue(tail.contains("notifications/tools/list_changed"), tail);
    }

    /** 出口一:服务端主动关流 → readLine 返回 null(正常 EOF)。修复前即应绿,作为对照。 */
    @Test
    void eofExitFlushesTailFrame() throws Exception {
        System.setProperty(PROP, "0"); // 关看门狗,确保走的是"正常 EOF"而非空闲超时异常
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newCachedThreadPool();
        HttpServer server = startServer(pool, release);
        HttpTransport t = null;
        try {
            t = openStream(server);
            awaitSentinel(t);
            assertTrue(awaitHalfBuffered(t, 3000), "半帧应已压在解析器里");
            release.countDown(); // 服务端关流 → 正常 EOF
            assertTrue(awaitDead(t, 4000), "EOF 后守护线程应退出并置终态");
            assertTailFrame(t);
        } finally {
            release.countDown();
            if (t != null) {
                t.close();
            }
            server.stop(0);
            pool.shutdownNow();
        }
    }

    /** 出口二:IdleGuard 空闲超时从外部关流 → readLine 抛 IOException。修复前精确变红。 */
    @Test
    void idleTimeoutExitFlushesTailFrame() throws Exception {
        System.setProperty(PROP, "700");
        CountDownLatch release = new CountDownLatch(1); // 永不 countDown:服务端不写也不关流
        ExecutorService pool = Executors.newCachedThreadPool();
        HttpServer server = startServer(pool, release);
        HttpTransport t = null;
        try {
            t = openStream(server);
            awaitSentinel(t);
            assertTrue(awaitHalfBuffered(t, 3000), "半帧应已压在解析器里");
            // 看门狗超时关流 → readLine 抛 IOException → catch → finally(修复前跳过 flush)
            assertTrue(awaitDead(t, 6000), "空闲看门狗应关流,让守护线程以 IOException 收尾");
            assertTailFrame(t);
        } finally {
            release.countDown();
            if (t != null) {
                t.close();
            }
            server.stop(0);
            pool.shutdownNow();
        }
    }

    /** 出口三:close() 关底层流(并 interrupt 守护线程)→ readLine 抛 IOException。修复前精确变红。 */
    @Test
    void closeExitFlushesTailFrame() throws Exception {
        System.setProperty(PROP, "5000"); // 留足窗口,确保收尾由 close() 而非看门狗触发
        CountDownLatch release = new CountDownLatch(1); // 服务端一直不关,由 close() 从客户端关
        ExecutorService pool = Executors.newCachedThreadPool();
        HttpServer server = startServer(pool, release);
        HttpTransport t = null;
        try {
            t = openStream(server);
            awaitSentinel(t);
            assertTrue(awaitHalfBuffered(t, 3000), "半帧应已压在解析器里");
            t.close(); // 关 getRawIn + interrupt → readLine 抛 IOException
            assertTrue(awaitDead(t, 4000), "close() 后守护线程应退出并置终态");
            assertTailFrame(t);
        } finally {
            release.countDown();
            if (t != null) {
                t.close();
            }
            server.stop(0);
            pool.shutdownNow();
        }
    }
}
