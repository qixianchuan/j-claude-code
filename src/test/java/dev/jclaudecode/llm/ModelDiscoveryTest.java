package dev.jclaudecode.llm;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 模型发现(notes/327,学自 soloncode-ref ModelSpecService"远程拉取+失败不影响主流程")。 */
class ModelDiscoveryTest {

    /** 起一个本地 mock 端点,返回给定状态码与响应体;返回 base url。 */
    private static String serve(int status, String body) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @Test
    void parsesOpenAiStyleList() throws Exception {
        String base = serve(200,
                "{\"object\":\"list\",\"data\":[{\"id\":\"gpt-4o\"},{\"id\":\"gpt-3.5-turbo\"},{\"id\":\"gpt-4o\"}]}");
        List<String> ids = ModelDiscovery.list(base, "sk-test", false);
        // 排序 + 去重(大小写不敏感)
        assertEquals(List.of("gpt-3.5-turbo", "gpt-4o"), ids);
    }

    @Test
    void parsesAnthropicStyleList() throws Exception {
        String base = serve(200,
                "{\"data\":[{\"id\":\"claude-sonnet-4-5\"},{\"id\":\"claude-opus-4-1\"}]}");
        List<String> ids = ModelDiscovery.list(base, "sk-ant", true);
        assertEquals(List.of("claude-opus-4-1", "claude-sonnet-4-5"), ids);
    }

    @Test
    void trailingSlashAndEmptyDataTolerated() throws Exception {
        String base = serve(200, "{\"data\":[]}");
        assertTrue(ModelDiscovery.list(base + "/", "k", false).isEmpty(), "空列表返回空,不报错");
    }

    @Test
    void unauthorizedAndServerErrorAreDescriptive() throws Exception {
        String base401 = serve(401, "{\"error\":{\"message\":\"invalid api key\"}}");
        IOException e1 = assertThrows(IOException.class,
                () -> ModelDiscovery.list(base401, "bad", false));
        assertTrue(e1.getMessage().contains("401"), "状态码必须在错误信息里: " + e1.getMessage());

        String base500 = serve(500, "boom");
        IOException e2 = assertThrows(IOException.class,
                () -> ModelDiscovery.list(base500, "k", false));
        assertTrue(e2.getMessage().contains("500"));
    }

    @Test
    void connectionRefusedBecomesIoException() {
        // 未监听端口:连接拒绝 → IOException(不向上漏原始连接异常)
        assertThrows(IOException.class,
                () -> ModelDiscovery.list("http://127.0.0.1:1", "k", false));
    }

    @Test
    void parseIdsRejectsGarbage() {
        // round 490 语义变更(非为变绿而改):原先抛 IllegalStateException(未检查)。
        // 未检查异常会穿透 REPL 的 /models 调用点(那里只 catch IOException/
        // InterruptedException)直接把进程打挂 —— 网关返回 200 + 非 JSON 时必现。
        // 解析失败本就是 IO 语义的一部分,改为 IOException 后调用方能正常降级成提示。
        assertThrows(IOException.class, () -> ModelDiscovery.parseIds("not-json"));
    }

    @Test
    void baseUrlWithV1SuffixIsNotDoubled() {
        // §2.15:本仓把 /v1 作为 base 的规范取值,拼 /v1/models 时不能重复
        assertEquals("https://api.openai.com", ModelDiscovery.dirnameOf("https://api.openai.com/v1"));
        assertEquals("https://api.openai.com", ModelDiscovery.dirnameOf("https://api.openai.com/v1/"));
        assertEquals("https://api.openai.com", ModelDiscovery.dirnameOf("https://api.openai.com"));
        assertEquals("http://localhost:11434", ModelDiscovery.dirnameOf("http://localhost:11434/v1"));
    }

    @TempDir
    java.nio.file.Path dir;

    @Test
    void missingSchemeBaseIsReportedAsIOException() {
        // R543(P1-2)：URI.create / HttpRequest.newBuilder 抛的是未检查的 IllegalArgumentException，
        // 而 /models 的调用方只 catch InterruptedException / IOException —— BASE_URL 写成
        // `api.openai.com/v1`（缺 scheme）或含空格时，REPL 主循环无兜底，进程直接退出。
        // 同一方法里 JSON 解析分支早已为同样问题把 ISE 转成 IOException，URL 分支是漏网的那一处。
        org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException.class,
                () -> ModelDiscovery.list("api.openai.com/v1", "k", false),
                "缺 scheme 必须转 IOException（未检查异常会炸穿 REPL 主循环）");
        org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException.class,
                () -> ModelDiscovery.list("http://my proxy/v1", "k", false),
                "含空格的 URL 同样要转 IOException");
    }

    @Test
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void stalledResponseBodyIsBoundedByIdleWatchdog() throws Exception {
        // 第 13 批(OPEN-ITEMS §2.22):旧实现 http.send(ofString) 把响应体读取封在 send 内,
        // HttpRequest.timeout(8s) 只保护到响应头 —— 对端发完头后停住不发完 body 会无限阻塞。
        // 现改走 sendAndRead(空闲看门狗取 min(全局 idle, 8s)):注入 300ms idle 后必须按时返回。
        String key = "jcc.api.idle.timeout.ms";
        String previous = System.getProperty(key);
        CountDownLatch arrived = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> {
            try {
                exchange.getRequestBody().readAllBytes();
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, 0); // chunked:先发响应头
                exchange.getResponseBody().write("{\"data\":[{\"id\":\"gpt-4o\"".getBytes(StandardCharsets.UTF_8));
                exchange.getResponseBody().flush();   // 半截 body 后停住不发
                arrived.countDown();
                release.await(10, TimeUnit.SECONDS);
            } catch (Exception ignored) {
                // 客户端看门狗关流/测试收尾:预期
            } finally {
                exchange.close();
            }
        });
        server.start();
        AtomicReference<Throwable> error = new AtomicReference<>();
        Thread worker = null;
        try {
            System.setProperty(key, "300");
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            worker = Thread.ofVirtual().start(() -> {
                try {
                    ModelDiscovery.list(base, "k", false);
                } catch (Throwable t) {
                    error.set(t);
                }
            });
            assertTrue(arrived.await(5, TimeUnit.SECONDS), "前置：服务端未在 5s 内发出半截响应");
            worker.join(3_000);
            assertFalse(worker.isAlive(), "模型列表响应体读取必须受空闲看门狗约束（旧实现无限阻塞）");
            IOException ex = assertInstanceOf(IOException.class, error.get(),
                    "空闲超时应转成可读 IOException: " + error.get());
            assertTrue(ex.getMessage().contains("空闲超时"), "应给出可读的超时说明: " + ex.getMessage());
        } finally {
            if (previous == null) {
                System.clearProperty(key);
            } else {
                System.setProperty(key, previous);
            }
            release.countDown();
            if (worker != null) {
                worker.join(3_000);
            }
            server.stop(0);
        }
    }
}
