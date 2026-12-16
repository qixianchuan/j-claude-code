package dev.jclaudecode.llm;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * 第 11 批（OPEN-ITEMS §1.2）：provider 相位 ESC 取消盲区的三窗口回归（先红后绿）。
 *
 * <p><b>三个窗口</b>（口径沿用第 3 批报告 §2.1）：
 * <ul>
 *   <li>(a) {@link Window#HEADER_WAIT} 等响应头：服务端收下请求但不发响应头 —— 旧实现
 *       {@code http.send} 阻塞到 {@code JCC_API_RESPONSE_TIMEOUT_MS}（默认 10 分钟）；</li>
 *   <li>(b) {@link Window#ZERO_FRAME} 响应头已到、首个 data 字节未到：阻塞在 {@code readLine()}；</li>
 *   <li>(c) {@link Window#INTER_FRAME_GAP} 帧间空隙：先吐一段文本增量，再停住不推后续帧。</li>
 * </ul>
 *
 * <p><b>测试纪律</b>（第 3 批 §2 定下）：用<b>真实 HttpServer + 真实 HttpClient</b>，
 * 两个 provider 各自实跑；不能用「立即返回 isCancelled()==true 的假 provider」（那恰好只测到
 * 有帧路径）。持有取消的线程用虚拟线程跑完整 {@code stream()}，断言它在取消后有界返回、
 * 以 {@link CancellationException} 收口、且线程中断标志为 false（取消不依赖中断标志，R548 红线）。
 *
 * <p><b>为什么 (b) 要等 250ms 再置取消</b>：响应头落到客户端没有可观察的回调，只能等本机
 * 本地回环把它送完（实测 < 10ms，250ms 留足裕度）—— 这只是让取消命中「readLine 窗口」的
 * 前置条件，不是断言依据；断言是取消后 3s 内返回与异常类型。取消前还断言 worker 仍存活。
 */
class ProviderCancelWindowTest {

    /** 取消的三个阻塞窗口，与第 3 批报告 §2.1 的 (a)(b)(c) 一一对应。 */
    enum Window {
        HEADER_WAIT,
        ZERO_FRAME,
        INTER_FRAME_GAP
    }

    enum Kind { ANTHROPIC, OPENAI }

    @ParameterizedTest(name = "Anthropic · {0}")
    @EnumSource(Window.class)
    void anthropicCancelUnblocksWindow(Window window) throws Exception {
        assertCancelUnblocks(Kind.ANTHROPIC, window);
    }

    @ParameterizedTest(name = "OpenAI · {0}")
    @EnumSource(Window.class)
    void openAiCancelUnblocksWindow(Window window) throws Exception {
        assertCancelUnblocks(Kind.OPENAI, window);
    }

    private void assertCancelUnblocks(Kind kind, Window window) throws Exception {
        AtomicBoolean cancel = new AtomicBoolean(false);
        CountDownLatch arrived = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        StringBuilder deltas = new StringBuilder();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1", ex -> handle(ex, kind, window, arrived, release));
        server.start();
        Thread worker = null;
        try {
            int port = server.getAddress().getPort();
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
            ChatProvider provider = kind == Kind.ANTHROPIC
                    ? new AnthropicProvider(URI.create("http://127.0.0.1:" + port + "/v1/messages"),
                            client, "test-key", "test-model", false)
                    : new OpenAICompatProvider("test-key", "http://127.0.0.1:" + port + "/v1",
                            "test-model", client);
            ChatProvider.Listener listener = new ChatProvider.Listener() {
                @Override
                public void onTextDelta(String text) {
                    synchronized (deltas) {
                        deltas.append(text);
                    }
                }

                @Override
                public boolean isCancelled() {
                    return cancel.get();
                }
            };
            AtomicReference<Throwable> error = new AtomicReference<>();
            AtomicBoolean interruptFlag = new AtomicBoolean();
            worker = Thread.ofVirtual().start(() -> {
                try {
                    provider.stream(new TurnRequest("hi", List.of(), List.of(), 100), listener);
                } catch (Throwable t) {
                    error.set(t);
                } finally {
                    interruptFlag.set(Thread.currentThread().isInterrupted());
                }
            });

            assertTrue(arrived.await(5, TimeUnit.SECONDS), "前置：服务端 5s 内未收到请求");
            if (window == Window.INTER_FRAME_GAP) {
                awaitDeltas(deltas, "前半段");
            } else if (window == Window.ZERO_FRAME) {
                // 让本机回环把响应头送到客户端，确保取消命中 readLine 窗口（见类注释）
                Thread.sleep(250);
            }
            assertTrue(worker.isAlive(), "前置：取消前 provider 应阻塞在 " + window + " 窗口");

            long startNs = System.nanoTime();
            cancel.set(true);
            worker.join(3_000);
            long elapsedMs = (System.nanoTime() - startNs) / 1_000_000;

            assertFalse(worker.isAlive(),
                    window + " 窗口：置取消后 3s 内必须返回（旧实现会盲等到响应头/idle 超时）");
            assertTrue(elapsedMs < 2_500, window + " 窗口取消耗时过长: " + elapsedMs + "ms");
            assertInstanceOf(CancellationException.class, error.get(),
                    window + " 窗口取消必须以 CancellationException 收口，实际: " + error.get());
            assertFalse(interruptFlag.get(), "取消不得依赖线程中断标志（R548 红线）");
            if (window == Window.INTER_FRAME_GAP) {
                synchronized (deltas) {
                    assertTrue(deltas.toString().contains("前半段"),
                            "帧间空隙前已产出的部分文本必须已经交给 listener: " + deltas);
                }
            }
        } finally {
            cancel.set(true);
            release.countDown();
            if (worker != null) {
                worker.join(3_000);
            }
            server.stop(0);
        }
    }

    private static void awaitDeltas(StringBuilder deltas, String expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            synchronized (deltas) {
                if (deltas.toString().contains(expected)) {
                    return;
                }
            }
            Thread.sleep(20);
        }
        fail("前置失败：5s 内未在 listener 收到文本增量「" + expected + "」");
    }

    private static void handle(HttpExchange ex, Kind kind, Window window,
            CountDownLatch arrived, CountDownLatch release) {
        try {
            ex.getRequestBody().readAllBytes();
            ex.getResponseHeaders().set("Content-Type", "text/event-stream");
            switch (window) {
                case HEADER_WAIT -> {
                    // 收下请求但不发响应头：客户端阻塞在「等响应头」窗口
                }
                case ZERO_FRAME -> {
                    // 只发响应头：客户端阻塞在「首字节未到」窗口
                    ex.sendResponseHeaders(200, 0);
                    ex.getResponseBody().flush();
                }
                case INTER_FRAME_GAP -> {
                    // 先发一段完整文本增量，再停住：客户端阻塞在「帧间空隙」窗口
                    ex.sendResponseHeaders(200, 0);
                    OutputStream os = ex.getResponseBody();
                    os.write(partialFrames(kind).getBytes(StandardCharsets.UTF_8));
                    os.flush();
                }
            }
            arrived.countDown();
            release.await(10, TimeUnit.SECONDS);
        } catch (IOException | InterruptedException ignored) {
            // 取消后客户端关连接：服务端读写抛错属预期；中断则结束 handler
        } finally {
            try {
                ex.close();
            } catch (Exception ignored) {
                // handler 收尾，关闭失败无可补救
            }
        }
    }

    /** 两家协议各自的「已产出前半段文本」帧（仅用于把客户端推进到帧间空隙）。 */
    private static String partialFrames(Kind kind) {
        if (kind == Kind.ANTHROPIC) {
            return "event: message_start\n"
                    + "data: {\"type\":\"message_start\",\"message\":{\"id\":\"m\",\"model\":\"t\"}}\n\n"
                    + "event: content_block_start\n"
                    + "data: {\"type\":\"content_block_start\",\"index\":0,"
                    + "\"content_block\":{\"type\":\"text\",\"text\":\"\"}}\n\n"
                    + "event: content_block_delta\n"
                    + "data: {\"type\":\"content_block_delta\",\"index\":0,"
                    + "\"delta\":{\"type\":\"text_delta\",\"text\":\"前半段\"}}\n\n";
        }
        return "data: {\"id\":\"1\",\"choices\":[{\"index\":0,"
                + "\"delta\":{\"role\":\"assistant\",\"content\":\"前半段\"},\"finish_reason\":null}]}\n\n";
    }
}