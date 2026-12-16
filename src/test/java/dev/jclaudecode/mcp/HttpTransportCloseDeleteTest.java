package dev.jclaudecode.mcp;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 13 批（OPEN-ITEMS §2.22）：{@code HttpTransport.close()} 的 DELETE 分支
 * 不得等待被对端卡住的响应体。
 *
 * <p>旧实现 {@code http.send(DELETE, BoundedBodyHandlers.ofString())} 把响应体读取封在
 * {@code send} 内，{@code timeout(10s)} 只保护到响应头 —— 服务端发完响应头与半截 body 后
 * 停住不发完时，{@code close()} 会被同步挂起。现改为 {@code ofInputStream()} 拿到响应头后
 * 立即关流，不等 body。
 */
class HttpTransportCloseDeleteTest {

    private static final String INIT_REQUEST =
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}}";

    @Test
    void closeReturnsWithoutWaitingForStalledDeleteResponseBody() throws Exception {
        CountDownLatch deleteArrived = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/mcp", ex -> handle(ex, deleteArrived, release));
        server.start();
        HttpTransport transport = new HttpTransport(
                "http://127.0.0.1:" + server.getAddress().getPort() + "/mcp", Map.of());
        Thread closer = null;
        try {
            transport.send(INIT_REQUEST);
            String firstLine = transport.receiveLine();
            assertTrue(firstLine.contains("\"result\""), "前置：握手响应应可读: " + firstLine);
            assertEquals(HttpTransport.Mode.NEW, transport.mode(),
                    "前置：握手成功且带 Mcp-Session-Id 后应进入 NEW 模式（close() 才会发 DELETE）");

            closer = Thread.ofVirtual().start(transport::close);
            assertTrue(deleteArrived.await(5, TimeUnit.SECONDS), "前置：DELETE 请求未在 5s 内到达服务端");
            closer.join(3_000);
            assertFalse(closer.isAlive(),
                    "close() 不得等待被对端卡住的 DELETE 响应体（旧 ofString 形态会挂起）");
        } finally {
            release.countDown();
            if (closer != null) {
                closer.join(3_000);
            }
            server.stop(0);
        }
    }

    private static void handle(HttpExchange ex, CountDownLatch deleteArrived, CountDownLatch release) {
        try (ex) {
            String method = ex.getRequestMethod();
            if ("POST".equals(method)) {
                ex.getRequestBody().readAllBytes();
                String json = "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}";
                byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Type", "application/json");
                ex.getResponseHeaders().set("Mcp-Session-Id", "sess-close-1");
                ex.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(bytes);
                }
            } else if ("DELETE".equals(method)) {
                ex.getRequestBody().readAllBytes();
                ex.sendResponseHeaders(200, 0); // chunked：先发响应头
                ex.getResponseBody().write('{');
                ex.getResponseBody().flush();   // 半截 body 后停住不发完
                deleteArrived.countDown();
                release.await(10, TimeUnit.SECONDS);
            } else {
                ex.sendResponseHeaders(405, -1);
            }
        } catch (Exception ignored) {
            // 客户端关流/测试收尾：预期
        }
    }
}