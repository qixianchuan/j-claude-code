package dev.jclaudecode.net;

import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/**
 * 可取消的流式 HTTP 发送（第 11 批，OPEN-ITEMS §1.2）：补上「等响应头」阶段的取消盲区。
 *
 * <p><b>为什么需要</b>：{@code http.send(...)} 在响应头到达前是不可打断的阻塞调用 ——
 * 用户按 ESC 后只能等 {@code JCC_API_RESPONSE_TIMEOUT_MS}（默认 10 分钟）超时才返回。
 * 第 3 批实测确认 {@code sendAsync} 的 CompletableFuture 在响应头到达即 complete，
 * 因此本类只负责窗口 (a)「等响应头」：{@code sendAsync} + 每 {@value #CANCEL_POLL_MS}ms
 * 轮询一次取消，命中即 {@code future.cancel(true)} 并抛 {@link CancellationException}。
 *
 * <p><b>窗口 (b)(c) 不在这里</b>：「响应头已到、首字节未到」与「帧间空隙」的阻塞发生在
 * 响应体 {@code readLine()} 上（future 早已 complete，取消不到它），由
 * {@link IdleGuard#wrap(InputStream, long, BooleanSupplier)} 的取消感知变体从外部关流解决。
 * 两者配合覆盖三窗口；若只做其一是「部分修复」，不得单独上线。
 *
 * <p><b>取消不依赖线程中断</b>（R548 红线）：全程只轮询 {@code cancelled} 这个布尔条件，
 * 不做任何 {@code Thread.interrupt()}；线程被真正中断（Ctrl+C 等）时仍按既有口径把
 * {@link InterruptedException} 抛出并保留中断位。
 *
 * <p><b>迟到响应的收尾</b>：取消与响应头到达存在竞态 —— {@code future.cancel(true)} 可能
 * 输掉竞态，响应体稍后才交到 future 上。此时用 {@code whenComplete} 把迟到的响应体关掉，
 * 避免漏一条连接（与 {@code HttpTransport} 关流归连接池同一条纪律）。
 */
public final class CancellableHttp {

    /** 等响应头期间轮询取消的间隔（毫秒）。越短取消越跟手，过长则与同步阻塞无异。 */
    static final long CANCEL_POLL_MS = 50L;

    private CancellableHttp() {
    }

    /**
     * 发送请求并在等待响应头期间轮询取消。
     *
     * <p>语义与 {@code http.send(request, BodyHandlers.ofInputStream())} 对齐：
     * 响应头到达即返回 {@code HttpResponse<InputStream>}（响应体未读）；差异只在于等待期间
     * 若 {@code cancelled} 变真，立即取消请求并抛 {@link CancellationException}。
     *
     * @param http      使用的 HttpClient
     * @param request   已完成构建的请求（超时由 {@code HttpRequest.timeout} 照旧生效）
     * @param cancelled 取消条件（通常取自 {@code listener.isCancelled()}）；{@code null} 表示不轮询取消
     * @return 响应头已到达的响应（响应体是未读取的 {@link InputStream}，由调用方负责关闭）
     * @throws CancellationException 等待响应头期间取消了本轮（{@code cancelled} 为真）
     * @throws IOException           网络错误、请求超时，或响应解码失败
     * @throws InterruptedException  调用线程被中断；抛出前已恢复中断标记
     */
    public static HttpResponse<InputStream> sendAwaitingCancel(
            HttpClient http, HttpRequest request, BooleanSupplier cancelled)
            throws IOException, InterruptedException {
        CompletableFuture<HttpResponse<InputStream>> future =
                http.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream());
        while (true) {
            if (cancelled != null && cancelled.getAsBoolean()) {
                future.cancel(true);
                closeBodyIfLate(future);
                throw new CancellationException("用户取消了本轮");
            }
            try {
                return future.get(CANCEL_POLL_MS, TimeUnit.MILLISECONDS);
            } catch (TimeoutException stillWaiting) {
                // 还没拿到响应头：回到循环顶部再看一眼取消
            } catch (InterruptedException e) {
                future.cancel(true);
                closeBodyIfLate(future);
                Thread.currentThread().interrupt();
                throw e;
            } catch (ExecutionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof IOException io) {
                    throw io;
                }
                if (cause instanceof RuntimeException re) {
                    throw re;
                }
                if (cause instanceof Error err) {
                    throw err;
                }
                throw new IOException("HTTP 请求失败", cause);
            }
        }
    }

    /**
     * 取消/中断与响应头到达竞态输了时，响应仍会稍后落到 future 上：挂一个完成回调把它的
     * 响应体关掉，不让连接悬着。future 被 cancel 成功时回调立即以 {@code response == null} 运行（无操作）。
     */
    private static void closeBodyIfLate(CompletableFuture<HttpResponse<InputStream>> future) {
        future.whenComplete((late, error) -> {
            if (late != null) {
                try {
                    late.body().close();
                } catch (IOException ignored) {
                    // 已在取消/中断路径上：关流失败无法补救，连接最终由 HttpClient 空闲回收
                }
            }
        });
    }
}