package dev.jclaudecode.net;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.function.BooleanSupplier;

/**
 * SSE 流空闲看门狗(notes/335):把"网关卡在中途不再推数据"从永久挂死变成可报错的超时。
 *
 * <p><b>为什么需要</b>:JDK {@code HttpRequest.timeout()} 只保护到响应头,
 * 流一旦开始就没有任何超时能救。而 {@code BufferedReader.readLine()} 是阻塞调用,
 * 想打断它只能从外部把流关掉——本类就是干这个的。</p>
 *
 * <p><b>做法</b>:把原始流包一层记录"最后一次读到数据的时间",另起一个虚拟线程
 * 轮询;超时就从外部 {@code close()},阻塞中的 read 立刻抛 {@link IOException},
 * 由调用方转成人类可读的超时错误。虚拟线程空闲时几乎不占资源,且随请求结束而退出。</p>
 *
 * <p><b>刻意取舍</b>:看门狗线程在流被正常关闭后自行退出,不做全局线程池——
 * 避免"一个永不回收的调度线程"变成新的泄漏点(本仓库历史上踩过守护线程泄漏)。</p>
 */
public final class IdleGuard {

    /**
     * 取消感知看门狗的轮询间隔（毫秒；第 11 批，OPEN-ITEMS §1.2）。
     *
     * <p>与空闲超时的 1s 轮询分开：取消是用户按 ESC 后的交互反馈，需要亚秒级响应；
     * 100ms 把取消延迟压在 ~100ms 量级，同时每个活跃流每秒只多醒 10 次（虚拟线程 sleep 成本可忽略）。
     */
    static final long CANCEL_POLL_MS = 100L;

    private IdleGuard() {
    }

    /**
     * 包裹输入流并启动空闲看门狗（不感知取消，与第 11 批之前逐字同语义）。
     *
     * @param in         原始响应流
     * @param idleMillis 最长允许的无数据时间;{@code <= 0} 表示不启用(原样返回,零开销)
     * @return 被包裹的流;用 {@link #wasIdleClosed(InputStream)} 可判断超时是否发生过
     */
    public static InputStream wrap(InputStream in, long idleMillis) {
        return wrap(in, idleMillis, null);
    }

    /**
     * 取消感知变体（第 11 批，OPEN-ITEMS §1.2）：除空闲超时外，看门狗每
     * {@value #CANCEL_POLL_MS}ms 轮询一次 {@code cancelCheck}，返回 {@code true} 时从外部
     * {@code close()} 该流 —— 阻塞中的 {@code readLine()} 被唤醒并以 {@code IOException} 退出，
     * 调用方据此用 {@link #wasCancelledClosed(InputStream)} 翻译为取消。
     *
     * <p><b>为什么 idleMillis<=0 时仍起看门狗</b>：{@code 0} 是「关闭空闲超时」开关，
     * 不是「关闭取消」开关；关掉空闲看门狗不该让 ESC 在阻塞读期间失效。此时看门狗只轮询
     * 取消，不判空闲。
     *
     * @param in          原始响应流；{@code null} 时原样返回
     * @param idleMillis  最长允许的无数据时间；{@code <= 0} 表示不做空闲超时检测
     * @param cancelCheck 取消轮询；{@code null} 表示纯空闲看门狗（与两参重载逐字同语义）
     * @return 被包裹的流
     */
    public static InputStream wrap(InputStream in, long idleMillis, BooleanSupplier cancelCheck) {
        if (in == null) {
            return null;
        }
        if (idleMillis <= 0 && cancelCheck == null) {
            return in;
        }
        Guarded guarded = new Guarded(in, idleMillis);
        Thread.ofVirtual().start(() -> watchdog(guarded, cancelCheck));
        return guarded;
    }

    /** 该流是否因空闲超时被看门狗关闭(用于把 IOException 翻译成明确的超时错误)。 */
    public static boolean wasIdleClosed(InputStream in) {
        return in instanceof Guarded g && g.idleClosed();
    }

    /** 该流是否因取消轮询命中而被看门狗关闭（调用方据此翻译成取消，而不是超时/网络错误）。 */
    public static boolean wasCancelledClosed(InputStream in) {
        return in instanceof Guarded g && g.cancelledClosed();
    }

    private static void watchdog(Guarded guarded, BooleanSupplier cancelCheck) {
        // 纯空闲看门狗保持原节拍(≤1s)；取消感知时统一用更细的 CANCEL_POLL_MS。
        long step = cancelCheck != null ? CANCEL_POLL_MS : Math.min(1_000L, guarded.limitMillis());
        try {
            while (!guarded.isClosed()) {
                Thread.sleep(step);
                if (guarded.isClosed()) {
                    return;
                }
                if (cancelCheck != null && cancelCheck.getAsBoolean()) {
                    guarded.markCancelledClosed();
                    guarded.close();   // 唤醒阻塞在 read 上的主线程
                    return;
                }
                if (guarded.limitMillis() > 0 && guarded.idleMillis() >= guarded.limitMillis()) {
                    guarded.markIdleClosed();
                    guarded.close();   // 唤醒阻塞在 read 上的主线程
                    return;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException e) {
            // 关流失败:主线程多半已经收尾,看门狗直接退出
        }
    }

    /** 记录读活动 + 可被外部关闭的流包装。 */
    static final class Guarded extends FilterInputStream {

        private final long limitMillis;
        private volatile long lastReadNanos = System.nanoTime();
        private volatile boolean closed;
        private volatile boolean idleClosed;
        private volatile boolean cancelledClosed;

        Guarded(InputStream in, long limitMillis) {
            super(in);
            this.limitMillis = limitMillis;
        }

        long limitMillis() {
            return limitMillis;
        }

        boolean isClosed() {
            return closed;
        }

        boolean idleClosed() {
            return idleClosed;
        }

        void markIdleClosed() {
            idleClosed = true;
        }

        boolean cancelledClosed() {
            return cancelledClosed;
        }

        void markCancelledClosed() {
            cancelledClosed = true;
        }

        long idleMillis() {
            return (System.nanoTime() - lastReadNanos) / 1_000_000L;
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            lastReadNanos = System.nanoTime();
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = super.read(b, off, len);
            lastReadNanos = System.nanoTime();
            return n;
        }

        @Override
        public void close() throws IOException {
            closed = true;
            super.close();
        }
    }
}
