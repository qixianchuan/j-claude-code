package dev.jclaudecode.tool;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.Charset;
import java.util.Objects;

/**
 * 子进程输出流的有界捕获（第 14 批，OPEN-ITEMS §2.23）。
 *
 * <p><b>为什么需要它</b>：R520（notes/429）把 {@code BashTool.StreamCapture} 的
 * 「按 8KB 字节块各自 {@code new String(bytes, charset)}」改成 {@link InputStreamReader}
 * 增量解码 —— 但同一病根在另外三处子进程抽干点仍原样存在：{@code TestsPassValidator}、
 * {@code Hooks.drain}、{@code Cli.runGit}。多字节字符（GBK 中文 / UTF-8）恰好跨读块边界时
 * 会被劈成两半、各自解成替换符 U+FFFD。同时 {@code TestsPassValidator} 的注释声称
 * 「有界读取（最终只保留尾部）」，实现却把全部输出追加进无界 {@code StringBuilder}；
 * {@code Hooks} 的 stdout 还会被拼进用户输入（UserPromptSubmit 附加上下文），
 * 一个刷日志的 hook 就能把内存与 prompt 一起打爆。
 *
 * <p><b>统一口径</b>：经 {@link InputStreamReader} 读 {@code char[]}（解码器内部跨块缓存
 * 半个字符），捕获缓冲恒定封顶；超限时继续把字节从管道读走丢弃（不让子进程堵在写管道上）。
 * 抽干线程与读快照的线程可以并发（{@link Head#text()} / {@link Tail#text()} 均同步）。
 *
 * <p>本类负责关闭传入的流（经 {@link InputStreamReader} 的 {@code try}-with-resources），
 * 读失败按 EOF 处理 —— 与三个调用点原先的 {@code drain} 行为一致。
 */
public final class ProcessOutputDrain {

    /** 单次读取的字符缓冲大小（与 {@code BashTool.StreamCapture} 的 4096 同量级）。 */
    private static final int READ_BUFFER_CHARS = 4096;

    private ProcessOutputDrain() {
    }

    /**
     * 保留输出<b>头部</b>的有界捕获（{@code Hooks}：首行阻断理由 / 告警 / 用户输入附加上下文；
     * {@code Cli.runGit}：只取首行分支名与判断是否为空）。
     *
     * <p>线程安全：{@link #drain} 在抽干线程追加，主线程可在有界 {@code join} 超时后
     * 随时调 {@link #text()} 拿快照（与 {@code BashTool.StreamCapture} 同口径）。
     */
    public static final class Head {

        private final int maxChars;
        private final StringBuilder buf;
        private boolean truncated;

        /**
         * @param maxChars 最多保留的字符数，必须 {@code > 0}
         * @throws IllegalArgumentException maxChars {@code <= 0}
         */
        public Head(int maxChars) {
            if (maxChars <= 0) {
                throw new IllegalArgumentException("maxChars 必须 > 0,实际 " + maxChars);
            }
            this.maxChars = maxChars;
            this.buf = new StringBuilder(Math.min(maxChars, 8192));
        }

        /**
         * 在当前线程增量解码并排空 {@code in}（本方法负责关闭 {@code in}）。
         *
         * <p>只保留前 {@code maxChars} 个字符，超出部分继续从流里读走丢弃（不阻塞子进程），
         * 并把 {@link #truncated()} 置真。流被关闭 / 子进程被杀导致的读失败按 EOF 处理：
         * 已捕获的部分仍然有效（与旧 {@code drain} 同口径）。
         *
         * @param in      子进程输出流（由本方法负责关闭，不得为 {@code null}）
         * @param charset 输出字符集（{@code ShellRunner.outputCharset()} 等）
         * @throws NullPointerException 任一参数为 {@code null}
         */
        public void drain(InputStream in, Charset charset) {
            Objects.requireNonNull(in, "in");
            Objects.requireNonNull(charset, "charset");
            try (Reader reader = new InputStreamReader(in, charset)) {
                char[] chunk = new char[READ_BUFFER_CHARS];
                int n;
                while ((n = reader.read(chunk)) != -1) {
                    append(chunk, n);
                }
            } catch (IOException ignored) {
                // 流断了就算了:已经读到的部分够用(与三个调用点旧 drain 同口径)
            }
        }

        private synchronized void append(char[] chunk, int n) {
            int room = maxChars - buf.length();
            if (room <= 0) {
                truncated = true;
                return;
            }
            int take = Math.min(room, n);
            buf.append(chunk, 0, take);
            if (take < n) {
                truncated = true;
            }
        }

        /** 当前已捕获的头部文本快照（线程安全）。 */
        public synchronized String text() {
            return buf.toString();
        }

        /** 是否因超过 {@code maxChars} 发生截断。 */
        public synchronized boolean truncated() {
            return truncated;
        }
    }

    /**
     * 只保留输出<b>尾部</b>的有界捕获（{@code TestsPassValidator}：最终只取输出尾部 500 字符）。
     *
     * <p>内部是容量恒为 {@code maxChars} 的字符环形缓冲：总输出再大也只占
     * {@code 2 * maxChars} 字节（{@code char[]}）内存，内存有界不随输出增长。
     */
    public static final class Tail {

        private final char[] ring;
        private int start;
        private int size;

        /**
         * @param maxChars 最多保留的尾部字符数，必须 {@code > 0}
         * @throws IllegalArgumentException maxChars {@code <= 0}
         */
        public Tail(int maxChars) {
            if (maxChars <= 0) {
                throw new IllegalArgumentException("maxChars 必须 > 0,实际 " + maxChars);
            }
            this.ring = new char[maxChars];
        }

        /**
         * 在当前线程增量解码并排空 {@code in}（本方法负责关闭 {@code in}）。
         *
         * <p>始终只保留最近读到的 {@code maxChars} 个字符；更早的字符随环形缓冲覆盖丢弃。
         * 流被关闭 / 子进程被杀导致的读失败按 EOF 处理（与旧实现同口径）。
         *
         * @param in      子进程输出流（由本方法负责关闭，不得为 {@code null}）
         * @param charset 输出字符集（{@code ShellRunner.outputCharset()} 等）
         * @throws NullPointerException 任一参数为 {@code null}
         */
        public void drain(InputStream in, Charset charset) {
            Objects.requireNonNull(in, "in");
            Objects.requireNonNull(charset, "charset");
            try (Reader reader = new InputStreamReader(in, charset)) {
                char[] chunk = new char[READ_BUFFER_CHARS];
                int n;
                while ((n = reader.read(chunk)) != -1) {
                    append(chunk, n);
                }
            } catch (IOException ignored) {
                // 流断了就算了:已经读到的部分够用(与旧实现同口径)
            }
        }

        private synchronized void append(char[] chunk, int n) {
            int cap = ring.length;
            if (n >= cap) {
                // 本次块已装满整个容量:之前的全部被挤掉,只留块尾 cap 个字符
                System.arraycopy(chunk, n - cap, ring, 0, cap);
                start = 0;
                size = cap;
                return;
            }
            int pos = (start + size) % cap;
            int first = Math.min(n, cap - pos);
            System.arraycopy(chunk, 0, ring, pos, first);
            if (first < n) {
                System.arraycopy(chunk, first, ring, 0, n - first);
            }
            if (size + n <= cap) {
                size += n;
            } else {
                start = (start + (size + n - cap)) % cap;
                size = cap;
            }
        }

        /** 当前已捕获的尾部文本快照（线程安全）；不超过 {@code maxChars} 个字符。 */
        public synchronized String text() {
            if (size == 0) {
                return "";
            }
            char[] out = new char[size];
            int first = Math.min(size, ring.length - start);
            System.arraycopy(ring, start, out, 0, first);
            if (first < size) {
                System.arraycopy(ring, 0, out, first, size - first);
            }
            return new String(out);
        }
    }
}