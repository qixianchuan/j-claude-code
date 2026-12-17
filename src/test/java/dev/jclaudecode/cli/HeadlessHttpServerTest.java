package dev.jclaudecode.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 无头 HTTP SSE 服务(notes/329,学自 soloncode-ref /web/run:同内核/鉴权必须/result 收尾)。 */
class HeadlessHttpServerTest {

    private static final java.util.function.Consumer<String> NO_DELTA = s -> {
    };

    @Test
    void startRejectedWithoutToken() {
        HeadlessHttpServer server = new HeadlessHttpServer("  ", (p, d) -> "x");
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> server.start(0));
        assertTrue(e.getMessage().contains("JCC_HTTP_TOKEN"), "必须明说需要 token: " + e.getMessage());
    }

    @Test
    void doubleStartRejectedAndOriginalServerStillServes() throws Exception {
        HeadlessHttpServer server = new HeadlessHttpServer("tok", (p, d) -> "x");
        int port = server.start(0);
        try {
            // 不经 stop 二次 start:必须拒绝,而不是覆盖字段让旧 server+线程池双双泄漏
            IllegalStateException e = assertThrows(IllegalStateException.class,
                    () -> server.start(0));
            assertTrue(e.getMessage().contains("stop()"), "提示应指明先 stop: " + e.getMessage());
            // 原服务不受影响,仍可正常服务
            HttpClient client = HttpClient.newHttpClient();
            HttpResponse<String> health = client.send(HttpRequest.newBuilder()
                            .uri(URI.create("http://127.0.0.1:" + port + "/health")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, health.statusCode());
        } finally {
            server.stop();
        }
    }

    @Test
    void healthIsOpenButRunRequiresBearer() throws Exception {
        HeadlessHttpServer server = new HeadlessHttpServer("tok-123",
                (p, d) -> { d.accept("hi"); return "done"; });
        int port = server.start(0);
        try {
            HttpClient client = HttpClient.newHttpClient();
            // /health 免鉴权
            HttpResponse<String> health = client.send(HttpRequest.newBuilder()
                            .uri(URI.create("http://127.0.0.1:" + port + "/health")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, health.statusCode());
            assertTrue(health.body().contains("ok"));
            // /run 无 token → 401
            HttpResponse<String> noAuth = client.send(HttpRequest.newBuilder()
                            .uri(URI.create("http://127.0.0.1:" + port + "/run"))
                            .POST(HttpRequest.BodyPublishers.ofString("{\"prompt\":\"hi\"}")).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(401, noAuth.statusCode());
            // token 错 → 401
            HttpResponse<String> badAuth = client.send(HttpRequest.newBuilder()
                            .uri(URI.create("http://127.0.0.1:" + port + "/run"))
                            .header("Authorization", "Bearer wrong")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"prompt\":\"hi\"}")).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(401, badAuth.statusCode());
        } finally {
            server.stop();
        }
    }

    @Test
    void runStreamsSseDeltasThenResult() throws Exception {
        StringBuilder deltas = new StringBuilder();
        HeadlessHttpServer server = new HeadlessHttpServer("tok",
                (p, d) -> {
                    d.accept("第一段");
                    d.accept("第二段");
                    return "最终答复";
                });
        int port = server.start(0);
        try {
            HttpResponse<String> resp = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder()
                            .uri(URI.create("http://127.0.0.1:" + port + "/run"))
                            .header("Authorization", "Bearer tok")
                            .timeout(Duration.ofSeconds(10))
                            .POST(HttpRequest.BodyPublishers.ofString("{\"prompt\":\"做什么\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, resp.statusCode());
            assertTrue(resp.headers().firstValue("Content-Type").orElse("")
                    .startsWith("text/event-stream"));
            String body = resp.body();
            assertTrue(body.contains("\"type\":\"delta\"") && body.contains("第一段")
                    && body.contains("第二段"));
            assertTrue(body.contains("\"type\":\"result\"") && body.contains("最终答复"));
            assertTrue(body.contains("\"is_error\":false"));
            // result 是最后一个事件(收尾即连接关闭)
            assertTrue(body.lastIndexOf("delta") < body.lastIndexOf("result"));
        } finally {
            server.stop();
        }
    }

    @Test
    void runRejectsMissingPromptWith400() throws Exception {
        HeadlessHttpServer server = new HeadlessHttpServer("tok", (p, d) -> "x");
        int port = server.start(0);
        try {
            HttpClient client = HttpClient.newHttpClient();
            // 缺 prompt
            HttpResponse<String> noPrompt = client.send(HttpRequest.newBuilder()
                            .uri(URI.create("http://127.0.0.1:" + port + "/run"))
                            .header("Authorization", "Bearer tok")
                            .POST(HttpRequest.BodyPublishers.ofString("{}")).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(400, noPrompt.statusCode());
            assertTrue(noPrompt.body().contains("prompt"));
            // 非法 JSON
            HttpResponse<String> bad = client.send(HttpRequest.newBuilder()
                            .uri(URI.create("http://127.0.0.1:" + port + "/run"))
                            .header("Authorization", "Bearer tok")
                            .POST(HttpRequest.BodyPublishers.ofString("not-json")).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(400, bad.statusCode());
            // GET /run
            HttpResponse<String> get = client.send(HttpRequest.newBuilder()
                            .uri(URI.create("http://127.0.0.1:" + port + "/run"))
                            .header("Authorization", "Bearer tok")
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(405, get.statusCode());
        } finally {
            server.stop();
        }
    }

    @Test
    void executorFailureBecomesIsErrorResult() throws Exception {
        HeadlessHttpServer server = new HeadlessHttpServer("tok", (p, d) -> {
            throw new IllegalStateException("模型连接失败");
        });
        int port = server.start(0);
        try {
            HttpResponse<String> resp = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder()
                            .uri(URI.create("http://127.0.0.1:" + port + "/run"))
                            .header("Authorization", "Bearer tok")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"prompt\":\"x\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            // 执行结论(非请求故障):200 + is_error(参照退出码映射)
            assertEquals(200, resp.statusCode());
            assertTrue(resp.body().contains("\"is_error\":true"));
            assertTrue(resp.body().contains("模型连接失败"));
        } finally {
            server.stop();
        }
    }

    /**
     * R504:请求体软上限 —— 超过 1MB 的 /run 请求按 413 拒绝(合法负载远小于此;
     * 此前 readAllBytes 无上限,失控客户端可撑爆堆)。
     */
    @Test
    void oversizedBodyRejectedWith413() throws Exception {
        HeadlessHttpServer server = new HeadlessHttpServer("tok", (p, d) -> "x");
        int port = server.start(0);
        try {
            byte[] huge = new byte[HeadlessHttpServer.MAX_BODY_BYTES + 1];
            java.util.Arrays.fill(huge, (byte) 'a');
            HttpResponse<String> resp = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder()
                            .uri(URI.create("http://127.0.0.1:" + port + "/run"))
                            .header("Authorization", "Bearer tok")
                            .POST(HttpRequest.BodyPublishers.ofByteArray(huge))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(413, resp.statusCode(), resp.body());
            assertTrue(resp.body().contains("too large"), resp.body());
        } finally {
            server.stop();
        }
    }

    /**
     * `--serve` 优雅停机：在途 /run 尚未结束时 stopGracefully 必须等待其完成并返回结果，
     * 而不是像 stop() 那样立刻切断连接（避免 SIGINT/SIGTERM 丢结果、会话不落盘）。
     */
    @Test
    void stopGracefullyWaitsForInFlightRun() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        HeadlessHttpServer server = new HeadlessHttpServer("tok", (p, d) -> {
            started.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("test timeout");
            }
            d.accept("done");
            return "final";
        });
        int port = server.start(0);
        ExecutorService clientPool = Executors.newSingleThreadExecutor();
        try {
            Future<HttpResponse<String>> response = clientPool.submit(() ->
                    HttpClient.newHttpClient().send(
                            HttpRequest.newBuilder()
                                    .uri(URI.create("http://127.0.0.1:" + port + "/run"))
                                    .header("Authorization", "Bearer tok")
                                    .timeout(Duration.ofSeconds(10))
                                    .POST(HttpRequest.BodyPublishers.ofString("{\"prompt\":\"hi\"}"))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString()));
            assertTrue(started.await(5, TimeUnit.SECONDS), "前置：在途 /run 应已开始执行");
            Thread releaser = new Thread(() -> {
                try {
                    Thread.sleep(150);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                release.countDown();
            }, "jcc-test-releaser");
            releaser.start();
            long startNanos = System.nanoTime();
            boolean drained = server.stopGracefully(3_000);
            long waitedMs = (System.nanoTime() - startNanos) / 1_000_000L;
            assertTrue(drained, "在途请求应在宽限期内结束");
            assertTrue(waitedMs >= 100,
                    "stopGracefully 应等待在途请求而不是立即停止(实际等待 " + waitedMs + "ms)");
            HttpResponse<String> resp = response.get(5, TimeUnit.SECONDS);
            assertEquals(200, resp.statusCode());
            assertTrue(resp.body().contains("\"final\""), "在途请求应正常收到 result: " + resp.body());
            assertTrue(resp.body().contains("\"is_error\":false"));
        } finally {
            release.countDown();
            clientPool.shutdownNow();
            server.stop();
        }
    }

    /** 优雅停机有硬上限：在途 /run 超过宽限期仍未结束时强制停止并返回 false，不无限等待。 */
    @Test
    void stopGracefullyIsBoundedWhenRunStuck() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        HeadlessHttpServer server = new HeadlessHttpServer("tok", (p, d) -> {
            started.countDown();
            // 故意吞掉中断，模拟不响应 shutdownNow 的长任务
            while (true) {
                try {
                    if (release.await(5, TimeUnit.SECONDS)) {
                        break;
                    }
                } catch (InterruptedException ignored) {
                    // 继续等测试收尾
                }
            }
            return "late";
        });
        int port = server.start(0);
        ExecutorService clientPool = Executors.newSingleThreadExecutor();
        try {
            clientPool.submit(() -> {
                try {
                    return HttpClient.newHttpClient().send(
                            HttpRequest.newBuilder()
                                    .uri(URI.create("http://127.0.0.1:" + port + "/run"))
                                    .header("Authorization", "Bearer tok")
                                    .timeout(Duration.ofSeconds(10))
                                    .POST(HttpRequest.BodyPublishers.ofString("{\"prompt\":\"hi\"}"))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
                } catch (Exception e) {
                    return null; // 强制停机切断连接是预期
                }
            });
            assertTrue(started.await(5, TimeUnit.SECONDS), "前置：卡住的 /run 应已开始执行");
            long startNanos = System.nanoTime();
            boolean drained = server.stopGracefully(200);
            long waitedMs = (System.nanoTime() - startNanos) / 1_000_000L;
            assertFalse(drained, "超过宽限期仍未结束应返回 false");
            assertTrue(waitedMs < 2_000, "stopGracefully 必须有界返回(实际 " + waitedMs + "ms)");
        } finally {
            release.countDown();
            clientPool.shutdownNow();
            server.stop();
        }
    }

    @TempDir
    Path dir;
}
