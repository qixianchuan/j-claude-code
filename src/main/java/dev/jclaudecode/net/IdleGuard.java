package dev.jclaudecode.net;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;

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

    private IdleGuard() {
    }

    /**
     * 包裹输入流并启动看门狗。
     *
     * @param in         原始响应流
     * @param idleMillis 最长允许的无数据时间;{@code <= 0} 表示不启用(原样返回,零开销)
     * @return 被包裹的流;用 {@link #wasIdleClosed(InputStream)} 可判断超时是否发生过
     */
    public static InputStream wrap(InputStream in, long idleMillis) {
        if (in == null || idleMillis <= 0) {
            return in;
        }
        Guarded guarded = new Guarded(in, idleMillis);
        Thread.ofVirtual().start(() -> watchdog(guarded));
        return guarded;
    }

    /** 该流是否因空闲超时被看门狗关闭(用于把 IOException 翻译成明确的超时错误)。 */
    public static boolean wasIdleClosed(InputStream in) {
        return in instanceof Guarded g && g.idleClosed();
    }

    private static void watchdog(Guarded guarded) {
        long check = Math.min(1_000L, guarded.limitMillis());
        try {
            while (!guarded.isClosed()) {
                Thread.sleep(check);
                if (guarded.isClosed()) {
                    return;
                }
                if (guarded.idleMillis() >= guarded.limitMillis()) {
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
