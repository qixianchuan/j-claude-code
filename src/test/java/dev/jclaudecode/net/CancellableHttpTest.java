package dev.jclaudecode.net;

import com.sun.net.httpserver.HttpServer;
import dev.jclaudecode.testing.TestHttpServer;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 30 批：{@link CancellableHttp} 直测补齐。
 *
 * <p>此前该类仅经由两个 Provider 的取消窗口测试间接触发（覆盖率 42%），
 * 成功路径、轮询等待、超时传播、连接失败、线程中断后的中断标记恢复均无直接断言。
 * 本类全部使用本地 HttpServer + 真实 HttpClient，不 mock。
 */
class CancellableHttpTest {

    private static HttpClient client() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofMillis(500)).build();
    }

    private static HttpRequest get(String url) {
        return HttpRequest.newBuilder(URI.create(url)).GET().build();
    }

    @Test
    void returnsResponseWithUnreadBodyWhenNotCancelled() throws Exception {
        try (TestHttpServer server = TestHttpServer.start()) {
            server.text("/ok", 200, "hello-body");
            HttpResponse<InputStream> response = CancellableHttp.sendAwaitingCancel(
                    client(), get(server.url("/ok")), () -> false);

            assertEquals(200, response.statusCode());
            try (InputStream body = response.body()) {
                assertEquals("hello-body", new String(body.readAllBytes(), StandardCharsets.UTF_8));
            }

            // null 取消条件等价于"不轮询取消"
            HttpResponse<InputStream> second = CancellableHttp.sendAwaitingCancel(
                    client(), get(server.url("/ok")), null);
            assertEquals(200, second.statusCode());
            second.body().close();
        }
    }

    @Test
    void keepsPollingWhileNotCancelledUntilHeadersArrive() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/slow", ex -> {
            try {
                Thread.sleep(140); // 超过 CANCEL_POLL_MS，至少经历一次 TimeoutException 轮询
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            byte[] bytes = "late-ok".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, bytes.length);
            try (var os = ex.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/slow";
            long start = System.nanoTime();
            HttpResponse<InputStream> response = CancellableHttp.sendAwaitingCancel(
                    client(), get(url), () -> false);
            long elapsedMs = (System.nanoTime() - start) / 1_000_000L;

            assertEquals(200, response.statusCode());
            try (InputStream body = response.body()) {
                assertEquals("late-ok", new String(body.readAllBytes(), StandardCharsets.UTF_8));
            }
            assertTrue(elapsedMs >= 100, "应确实等待到响应头到达，实际 " + elapsedMs + "ms");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void timeoutDuringHeaderWaitPropagatesAsIOException() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hang", ex -> {
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            ex.close();
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/hang";
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofMillis(120)).GET().build();
            long start = System.nanoTime();
            IOException ex = assertThrows(IOException.class,
                    () -> CancellableHttp.sendAwaitingCancel(client(), request, () -> false));
            long elapsedMs = (System.nanoTime() - start) / 1_000_000L;

            assertInstanceOf(HttpTimeoutException.class, ex, "HttpRequest.timeout 应原样传播");
            assertTrue(elapsedMs < 3_000, "超时应有界返回，实际 " + elapsedMs + "ms");
        } finally {
            release.countDown();
            server.stop(0);
        }
    }

    @Test
    void connectionFailurePropagatesAsIOException() throws Exception {
        int port;
        try (TestHttpServer server = TestHttpServer.start()) {
            port = server.port();
        }
        String url = "http://127.0.0.1:" + port + "/gone";
        assertThrows(IOException.class,
                () -> CancellableHttp.sendAwaitingCancel(client(), get(url), () -> false));
    }

    @Test
    void cancelDuringHeaderWaitThrowsPromptlyWithoutInterruptingThread() throws Exception {
        CountDownLatch arrived = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/stall", ex -> {
            arrived.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            ex.close();
        });
        server.start();
        AtomicBoolean cancel = new AtomicBoolean(false);
        AtomicReference<Throwable> error = new AtomicReference<>();
        AtomicBoolean interruptFlag = new AtomicBoolean();
        Thread worker = null;
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/stall";
            worker = Thread.ofVirtual().start(() -> {
                try {
                    CancellableHttp.sendAwaitingCancel(client(), get(url), cancel::get);
                } catch (Throwable t) {
                    error.set(t);
                } finally {
                    interruptFlag.set(Thread.currentThread().isInterrupted());
                }
            });
            assertTrue(arrived.await(5, TimeUnit.SECONDS), "服务端应收到请求");
            assertTrue(worker.isAlive(), "取消前应阻塞在等待响应头阶段");

            long start = System.nanoTime();
            cancel.set(true);
            worker.join(3_000);
            long elapsedMs = (System.nanoTime() - start) / 1_000_000L;

            assertFalse(worker.isAlive(), "置取消后 3s 内必须返回");
            assertTrue(elapsedMs < 2_500, "取消耗时过长: " + elapsedMs + "ms");
            assertInstanceOf(CancellationException.class, error.get(), "应以 CancellationException 收口");
            assertFalse(interruptFlag.get(), "取消不得依赖线程中断标志");
        } finally {
            cancel.set(true);
            release.countDown();
            if (worker != null) {
                worker.join(3_000);
            }
            server.stop(0);
        }
    }

    @Test
    void threadInterruptDuringHeaderWaitRestoresFlagAndThrowsInterruptedException() throws Exception {
        CountDownLatch arrived = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/stall", ex -> {
            arrived.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            ex.close();
        });
        server.start();
        AtomicReference<Throwable> error = new AtomicReference<>();
        AtomicBoolean interruptFlag = new AtomicBoolean();
        Thread worker = null;
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/stall";
            worker = Thread.ofVirtual().start(() -> {
                try {
                    CancellableHttp.sendAwaitingCancel(client(), get(url), () -> false);
                } catch (Throwable t) {
                    error.set(t);
                } finally {
                    interruptFlag.set(Thread.currentThread().isInterrupted());
                }
            });
            assertTrue(arrived.await(5, TimeUnit.SECONDS), "服务端应收到请求");
            assertTrue(worker.isAlive(), "中断前应阻塞在等待响应头阶段");

            long start = System.nanoTime();
            worker.interrupt();
            worker.join(3_000);
            long elapsedMs = (System.nanoTime() - start) / 1_000_000L;

            assertFalse(worker.isAlive(), "中断后 3s 内必须返回");
            assertTrue(elapsedMs < 2_500, "中断取消耗时过长: " + elapsedMs + "ms");
            assertInstanceOf(InterruptedException.class, error.get(),
                    "真实线程中断应仍抛 InterruptedException，实际: " + error.get());
            assertTrue(interruptFlag.get(), "抛出 InterruptedException 前必须恢复中断标记");
        } finally {
            release.countDown();
            if (worker != null) {
                worker.join(3_000);
            }
            server.stop(0);
        }
    }

    // ---------- 失败原因传播与迟到响应收尾（手写 HttpClient，非 Mockito） ----------

    @Test
    void runtimeExceptionCausePropagatesUnwrapped() {
        RuntimeException boom = new IllegalStateException("boom-runtime");
        HttpClient fake = new FakeHttpClient(CompletableFuture.failedFuture(boom));

        RuntimeException thrown = assertThrows(RuntimeException.class,
                () -> CancellableHttp.sendAwaitingCancel(fake,
                        get("http://fake.invalid/"), () -> false));
        assertSame(boom, thrown, "RuntimeException 原因应原样抛出");
    }

    @Test
    void errorCausePropagatesUnwrapped() {
        AssertionError boom = new AssertionError("boom-error");
        HttpClient fake = new FakeHttpClient(CompletableFuture.failedFuture(boom));

        AssertionError thrown = assertThrows(AssertionError.class,
                () -> CancellableHttp.sendAwaitingCancel(fake,
                        get("http://fake.invalid/"), () -> false));
        assertSame(boom, thrown, "Error 原因应原样抛出");
    }

    @Test
    void unexpectedCheckedCauseIsWrappedInIOException() {
        Exception odd = new Exception("odd-checked");
        HttpClient fake = new FakeHttpClient(CompletableFuture.failedFuture(odd));

        IOException thrown = assertThrows(IOException.class,
                () -> CancellableHttp.sendAwaitingCancel(fake,
                        get("http://fake.invalid/"), () -> false));
        assertSame(odd, thrown.getCause(), "未知受检异常应作为 cause 包装");
        assertTrue(thrown.getMessage().contains("HTTP 请求失败"), thrown.getMessage());
    }

    @Test
    void lateResponseAfterCancelIsClosed() {
        LatchedFuture future = new LatchedFuture();
        AtomicBoolean bodyClosed = new AtomicBoolean(false);
        TrackingResponse late = new TrackingResponse(bodyClosed);

        CancellationException thrown = assertThrows(CancellationException.class,
                () -> CancellableHttp.sendAwaitingCancel(
                        new FakeHttpClient(future), get("http://fake.invalid/"), () -> true));
        assertTrue(thrown.getMessage().contains("取消"));

        // cancel 未生效（竞态输了），响应迟到落到 future 上：完成回调必须关掉响应体
        assertTrue(future.complete(late), "future 应尚未完成");
        assertTrue(bodyClosed.get(), "取消后迟到的响应体必须被关闭，避免泄漏连接");
    }

    @Test
    void lateResponseAfterInterruptIsClosed() throws Exception {
        LatchedFuture future = new LatchedFuture();
        AtomicBoolean bodyClosed = new AtomicBoolean(false);
        TrackingResponse late = new TrackingResponse(bodyClosed);
        AtomicReference<Throwable> error = new AtomicReference<>();

        Thread worker = Thread.ofVirtual().start(() -> {
            try {
                CancellableHttp.sendAwaitingCancel(new FakeHttpClient(future),
                        get("http://fake.invalid/"), () -> false);
            } catch (Throwable t) {
                error.set(t);
            }
        });
        // future 永不完成，worker 必然阻塞在 future.get 上；留出调度时间后中断
        Thread.sleep(50);
        worker.interrupt();
        worker.join(3_000);
        assertFalse(worker.isAlive());
        assertInstanceOf(InterruptedException.class, error.get(), "应抛 InterruptedException");
        future.complete(late);
        assertTrue(bodyClosed.get(), "中断后迟到的响应体必须被关闭");
    }

    /** 可延迟完成的 future：cancel 返回 false 模拟"取消输掉竞态，响应稍后才到"。 */
    private static final class LatchedFuture extends CompletableFuture<HttpResponse<InputStream>> {
        @Override
        public boolean cancel(boolean mayInterruptIfRunning) {
            return false;
        }
    }

    private static final class TrackingResponse implements HttpResponse<InputStream> {
        private final AtomicBoolean closed;
        private final InputStream body;

        private TrackingResponse(AtomicBoolean closed) {
            this.closed = closed;
            this.body = new ByteArrayInputStream("late-body".getBytes(StandardCharsets.UTF_8)) {
                @Override
                public void close() throws IOException {
                    closed.set(true);
                    super.close();
                }
            };
        }

        @Override
        public int statusCode() {
            return 200;
        }

        @Override
        public HttpRequest request() {
            return null;
        }

        @Override
        public Optional<HttpResponse<InputStream>> previousResponse() {
            return Optional.empty();
        }

        @Override
        public java.net.http.HttpHeaders headers() {
            return null;
        }

        @Override
        public InputStream body() {
            return body;
        }

        @Override
        public Optional<javax.net.ssl.SSLSession> sslSession() {
            return Optional.empty();
        }

        @Override
        public URI uri() {
            return URI.create("http://fake.invalid/");
        }

        @Override
        public HttpClient.Version version() {
            return HttpClient.Version.HTTP_1_1;
        }
    }

    /** 手写 HttpClient 桩：只接管 sendAsync，其余抽象方法返回默认/不支持。 */
    private static final class FakeHttpClient extends HttpClient {
        private final CompletableFuture<HttpResponse<InputStream>> future;

        private FakeHttpClient(CompletableFuture<HttpResponse<InputStream>> future) {
            this.future = future;
        }

        @Override
        public Optional<java.net.CookieHandler> cookieHandler() {
            return Optional.empty();
        }

        @Override
        public Optional<Duration> connectTimeout() {
            return Optional.empty();
        }

        @Override
        public Redirect followRedirects() {
            return Redirect.NEVER;
        }

        @Override
        public Optional<java.net.ProxySelector> proxy() {
            return Optional.empty();
        }

        @Override
        public SSLContext sslContext() {
            return null;
        }

        @Override
        public SSLParameters sslParameters() {
            return null;
        }

        @Override
        public Optional<java.net.Authenticator> authenticator() {
            return Optional.empty();
        }

        @Override
        public Version version() {
            return Version.HTTP_1_1;
        }

        @Override
        public Optional<Executor> executor() {
            return Optional.empty();
        }

        @Override
        public <T> HttpResponse<T> send(HttpRequest request,
                                         HttpResponse.BodyHandler<T> responseBodyHandler) throws IOException {
            throw new IOException("not used in test");
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request,
                                                                HttpResponse.BodyHandler<T> responseBodyHandler) {
            return (CompletableFuture<HttpResponse<T>>) (CompletableFuture<?>) future;
        }

        @Override
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(
                HttpRequest request, HttpResponse.BodyHandler<T> responseBodyHandler,
                HttpResponse.PushPromiseHandler<T> pushPromiseHandler) {
            return sendAsync(request, responseBodyHandler);
        }
    }
}