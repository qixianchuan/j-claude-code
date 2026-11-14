package dev.jclaudecode.mcp;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * C4 纪律测试(第 3 批 C 路):GET 下行流每次开流都使用<b>全新</b>的 {@link SseFrameParser}。
 *
 * <p>修复前 {@code getParser} 只是构造时 new 一次的实例字段,开流不重置 —— "不串包"完全依赖
 * "{@code getStreamUnavailable} 终态永不重开"这一隐含不变量(全文件 4 处置 true、无处置回 false)。
 * 一旦将来允许 GET 流重连,同一 parser 实例跨流复用必串包(探针 B2)。修复后每次开流重置为
 * 全新实例,该隐含不变量不再是"不串包"的前提。
 *
 * <p>为什么用反射调 {@code maybeOpenGetStream}:只为把"开流动作"单独钉住,不碰生产可见性
 * (与 HttpTransportGetStreamAuditTest 的接缝同款)。断言 {@code getIn != null} 是为了排除
 * "开流根本没成功"造成的假红。
 */
class HttpTransportParserPerStreamTest {

    private static Object readField(HttpTransport t, String name) throws Exception {
        Field f = HttpTransport.class.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(t);
    }

    private static void openGetStream(HttpTransport t) throws Exception {
        Field mode = HttpTransport.class.getDeclaredField("mode");
        mode.setAccessible(true);
        mode.set(t, HttpTransport.Mode.NEW); // maybeOpenGetStream 只在 NEW 模式开流
        Method m = HttpTransport.class.getDeclaredMethod("maybeOpenGetStream");
        m.setAccessible(true);
        m.invoke(t);
    }

    @Test
    void openingGetStreamUsesFreshParserNotSharedAcrossStreams() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newCachedThreadPool();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(pool);
        server.createContext("/mcp", ex -> {
            // 保持流不关:守护线程阻塞在 readLine,getIn 恒非 null,排除假红
            ex.getResponseHeaders().set("Content-Type", "text/event-stream");
            ex.sendResponseHeaders(200, 0);
            OutputStream os = ex.getResponseBody();
            os.write("event: message\ndata: {}\n\n".getBytes(StandardCharsets.UTF_8));
            os.flush();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            try {
                os.close();
            } catch (IOException ignored) {
                // 收尾路径上关流失败无法补救
            }
            ex.close();
        });
        server.start();
        HttpTransport t = null;
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/mcp";
            t = new HttpTransport(url, Map.of());
            Object before = readField(t, "getParser");
            openGetStream(t);
            assertNotNull(readField(t, "getIn"), "必须真正走到成功开流分支,否则本用例是假红");
            Object after = readField(t, "getParser");
            assertNotNull(after);
            // 修复前:开流不重置 → before == after → 精确变红
            assertNotSame(before, after,
                    "每次开 GET 下行流都必须用全新 SseFrameParser,不能跨流复用"
                            + "(否则将来允许 GET 流重连时必串包)");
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
