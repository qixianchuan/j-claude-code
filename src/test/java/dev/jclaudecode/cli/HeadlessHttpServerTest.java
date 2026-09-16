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

    @TempDir
    Path dir;
}
