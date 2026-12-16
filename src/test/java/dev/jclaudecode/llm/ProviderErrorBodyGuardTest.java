package dev.jclaudecode.llm;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 12 批（OPEN-ITEMS §2.21）：provider 的 {@code >=300} 错误响应体读取也必须有界（空闲看门狗 + 取消轮询）。
 *
 * <p><b>缺陷形态</b>：旧实现错误分支直接 {@code BoundedReads.readDiagnostic(response.body(), 800, UTF_8)} ——
 * 网关返回 4xx/5xx 响应头后卡住不发完 body（或只发半截 JSON 就挂起）时，{@code readNBytes(800)}
 * 会无限阻塞：{@code HttpRequest.timeout()} 在收到响应头后不再保护 body 阶段，且错误分支没有
 * 挂 {@code IdleGuard}，ESC 取消也够不到这里。两个 provider 同构。
 *
 * <p><b>三组用例</b>（真实 HttpServer + 真实 HttpClient，两个 provider 各跑一遍）：
 * <ul>
 *   <li>取消：半截错误体发完后置取消 → 3s 内以 {@link CancellationException} 收口，中断标志 false；</li>
 *   <li>空闲超时：不发完错误体且不取消 → 受 {@code jcc.api.idle.timeout.ms} 约束，有界返回
 *       {@link HttpStatusException}（500，body 带「读取错误响应体超时」），而不是无限挂住；</li>
 *   <li>正常错误体：完整 500 JSON 照旧读出并带进 {@link HttpStatusException#body()}（回归对照）。</li>
 * </ul>
 */
class ProviderErrorBodyGuardTest {

    enum Kind { ANTHROPIC, OPENAI }

    private static final String IDLE_PROP = "jcc.api.idle.timeout.ms";

    @ParameterizedTest(name = "{0}")
    @EnumSource(Kind.class)
    void cancelUnblocksStalledErrorBody(Kind kind) throws Exception {
        AtomicBoolean cancel = new AtomicBoolean(false);
        CountDownLatch arrived = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        HttpServer server = stalledErrorServer(arrived, release);
        Thread worker = null;
        try {
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
            ChatProvider provider = provider(kind, server.getAddress().getPort(), client);
            AtomicReference<Throwable> error = new AtomicReference<>();
            AtomicBoolean interruptFlag = new AtomicBoolean();
            worker = Thread.ofVirtual().start(() -> {
                try {
                    provider.stream(new TurnRequest("hi", List.of(), List.of(), 100), listener(cancel));
                } catch (Throwable t) {
                    error.set(t);
                } finally {
                    interruptFlag.set(Thread.currentThread().isInterrupted());
                }
            });

            assertTrue(arrived.await(5, TimeUnit.SECONDS), "前置：服务端 5s 内未发出半截错误体");
            Thread.sleep(200); // 让 500 响应头与半截 body 落到客户端（见 ProviderCancelWindowTest 同款说明）
            assertTrue(worker.isAlive(), "前置：取消前 provider 应阻塞在错误响应体读取");

            long startNs = System.nanoTime();
            cancel.set(true);
            worker.join(3_000);
            long elapsedMs = (System.nanoTime() - startNs) / 1_000_000;

            assertFalse(worker.isAlive(),
                    "错误响应体读取阻塞时，取消后 3s 内必须返回（旧实现会无限阻塞在 readDiagnostic）");
            assertTrue(elapsedMs < 2_500, "取消耗时过长: " + elapsedMs + "ms");
            assertInstanceOf(CancellationException.class, error.get(),
                    "错误响应体读取期间的取消必须以 CancellationException 收口，实际: " + error.get());
            assertFalse(interruptFlag.get(), "取消不得依赖线程中断标志（R548 红线）");
        } finally {
            cancel.set(true);
            release.countDown();
            if (worker != null) {
                worker.join(3_000);
            }
            server.stop(0);
        }
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Kind.class)
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void idleTimeoutBoundsStalledErrorBody(Kind kind) throws Exception {
        String previous = System.getProperty(IDLE_PROP);
        CountDownLatch arrived = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        HttpServer server = stalledErrorServer(arrived, release);
        Thread worker = null;
        try {
            System.setProperty(IDLE_PROP, "300");
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
            ChatProvider provider = provider(kind, server.getAddress().getPort(), client);
            AtomicReference<Throwable> error = new AtomicReference<>();
            worker = Thread.ofVirtual().start(() -> {
                try {
                    provider.stream(new TurnRequest("hi", List.of(), List.of(), 100), listener(new AtomicBoolean(false)));
                } catch (Throwable t) {
                    error.set(t);
                }
            });

            assertTrue(arrived.await(5, TimeUnit.SECONDS), "前置：服务端 5s 内未发出半截错误体");
            worker.join(3_000);

            assertFalse(worker.isAlive(),
                    "错误响应体读取必须受空闲看门狗约束：不取消时也应在有界时间内返回（旧实现无限挂住）");
            HttpStatusException ex = assertInstanceOf(HttpStatusException.class, error.get(),
                    "空闲超时后仍应抛 HttpStatusException（保留重试判定所需的状态码）: " + error.get());
            assertEquals(500, ex.statusCode());
            assertTrue(ex.body().contains("读取错误响应体超时"), "应给出可读的超时说明: " + ex.body());
        } finally {
            if (previous == null) {
                System.clearProperty(IDLE_PROP);
            } else {
                System.setProperty(IDLE_PROP, previous);
            }
            release.countDown();
            if (worker != null) {
                worker.join(3_000);
            }
            server.stop(0);
        }
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Kind.class)
    void intactErrorBodyStillReported(Kind kind) throws Exception {
        byte[] payload = "{\"error\":{\"type\":\"overloaded_error\",\"message\":\"boom\"}}"
                .getBytes(StandardCharsets.UTF_8);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1", ex -> {
            try {
                ex.getRequestBody().readAllBytes();
                ex.getResponseHeaders().set("Content-Type", "application/json");
                ex.sendResponseHeaders(500, payload.length);
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(payload);
                }
            } catch (IOException ignored) {
                // 测试收尾时的连接关闭属预期
            } finally {
                try {
                    ex.close();
                } catch (Exception ignored) {
                    // handler 收尾
                }
            }
        });
        server.start();
        try {
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
            ChatProvider provider = provider(kind, server.getAddress().getPort(), client);
            HttpStatusException ex = org.junit.jupiter.api.Assertions.assertThrows(HttpStatusException.class,
                    () -> provider.stream(new TurnRequest("hi", List.of(), List.of(), 100),
                            listener(new AtomicBoolean(false))));
            assertEquals(500, ex.statusCode());
            assertTrue(ex.body().contains("overloaded_error"),
                    "完整的错误响应体必须照旧读出并带进异常: " + ex.body());
        } finally {
            server.stop(0);
        }
    }

    private static HttpServer stalledErrorServer(CountDownLatch arrived, CountDownLatch release) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1", ex -> handleStalled(ex, arrived, release));
        server.start();
        return server;
    }

    private static void handleStalled(HttpExchange ex, CountDownLatch arrived, CountDownLatch release) {
        try {
            ex.getRequestBody().readAllBytes();
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(500, 0); // chunked：先发响应头
            OutputStream os = ex.getResponseBody();
            os.write("{\"error\":{\"type\":\"overloaded_error\"".getBytes(StandardCharsets.UTF_8));
            os.flush(); // 只发半截 body 就停住
            arrived.countDown();
            release.await(10, TimeUnit.SECONDS);
        } catch (IOException | InterruptedException ignored) {
            // 客户端关连接（取消/超时）或测试收尾：属预期
        } finally {
            try {
                ex.close();
            } catch (Exception ignored) {
                // handler 收尾
            }
        }
    }

    private static ChatProvider.Listener listener(AtomicBoolean cancel) {
        return new ChatProvider.Listener() {
            @Override
            public void onTextDelta(String text) {
                // 错误分支不应产出文本增量
            }

            @Override
            public boolean isCancelled() {
                return cancel.get();
            }
        };
    }

    private static ChatProvider provider(Kind kind, int port, HttpClient client) {
        return kind == Kind.ANTHROPIC
                ? new AnthropicProvider(URI.create("http://127.0.0.1:" + port + "/v1/messages"),
                        client, "test-key", "test-model", false)
                : new OpenAICompatProvider("test-key", "http://127.0.0.1:" + port + "/v1",
                        "test-model", client);
    }
}