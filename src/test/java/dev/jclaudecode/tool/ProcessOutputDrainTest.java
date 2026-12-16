package dev.jclaudecode.tool;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 14 批（OPEN-ITEMS §2.23）：{@link ProcessOutputDrain} 的增量解码与有界捕获。
 *
 * <p>用自定义分块 {@link InputStream} 把多字节字符（UTF-8 / GBK）劈在底层 read 边界上，
 * 钉住「解码单元不是读取块」：旧实现按块 {@code new String(buf, 0, n, charset)} 独立解码
 * 时会产出 U+FFFD，这里必须逐字还原；头部/尾部捕获无论输出多长都只占封顶内存。
 */
class ProcessOutputDrainTest {

    /** 按给定字节块逐块交付的流（用来把多字节字符劈在 read 边界上）。 */
    private static final class ChunkedInputStream extends InputStream {
        private final byte[][] chunks;
        private int chunkIndex;
        private int pos;
        private int totalRead;

        ChunkedInputStream(byte[]... chunks) {
            this.chunks = chunks;
        }

        @Override
        public int read() {
            byte[] one = new byte[1];
            int n = read(one, 0, 1);
            return n == -1 ? -1 : (one[0] & 0xff);
        }

        @Override
        public int read(byte[] b, int off, int len) {
            while (chunkIndex < chunks.length && pos >= chunks[chunkIndex].length) {
                chunkIndex++;
                pos = 0;
            }
            if (chunkIndex >= chunks.length) {
                return -1;
            }
            byte[] cur = chunks[chunkIndex];
            int n = Math.min(len, cur.length - pos);
            System.arraycopy(cur, pos, b, off, n);
            pos += n;
            totalRead += n;
            return n;
        }

        int totalRead() {
            return totalRead;
        }
    }

    private static byte[] bytes(String s, Charset charset) {
        return s.getBytes(charset);
    }

    @Test
    void headDecodesMultibyteCharSplitAcrossReads() {
        // UTF-8 '中' = E4 B8 AD，刻意劈成三段交付（每段结束在半个字符上）
        byte[] utf8 = bytes("A中B", StandardCharsets.UTF_8);
        ChunkedInputStream in = new ChunkedInputStream(
                new byte[]{utf8[0], utf8[1]},
                new byte[]{utf8[2], utf8[3]},
                new byte[]{utf8[4]});
        ProcessOutputDrain.Head head = new ProcessOutputDrain.Head(100);
        head.drain(in, StandardCharsets.UTF_8);
        assertEquals("A中B", head.text(), "跨块的多字节字符必须完整还原，不得出现替换符");
        assertFalse(head.truncated(), "未超限不应置截断标记");
    }

    @Test
    void tailDecodesMultibyteCharSplitAcrossReads() {
        // GBK '中' = D6 D0，同样劈成两半交付
        byte[] gbk = bytes("x中y", Charset.forName("GBK"));
        ChunkedInputStream in = new ChunkedInputStream(
                new byte[]{gbk[0], gbk[1]},
                new byte[]{gbk[2], gbk[3]});
        ProcessOutputDrain.Tail tail = new ProcessOutputDrain.Tail(100);
        tail.drain(in, Charset.forName("GBK"));
        assertEquals("x中y", tail.text(), "GBK 多字节字符跨块也必须完整还原");
    }

    @Test
    void headKeepsPrefixAndStillDrainsWholeStream() {
        int total = 50_000;
        StringBuilder big = new StringBuilder(total);
        for (int i = 0; i < total; i++) {
            big.append((char) ('a' + (i % 26)));
        }
        byte[] all = bytes(big.toString(), StandardCharsets.UTF_8);
        // 切成 777 字节一块（非 2 的幂，制造不规则边界）
        java.util.List<byte[]> chunks = new java.util.ArrayList<>();
        int step = 777;
        for (int i = 0; i < all.length; i += step) {
            byte[] piece = new byte[Math.min(step, all.length - i)];
            System.arraycopy(all, i, piece, 0, piece.length);
            chunks.add(piece);
        }
        ChunkedInputStream in = new ChunkedInputStream(chunks.toArray(new byte[0][]));
        ProcessOutputDrain.Head head = new ProcessOutputDrain.Head(1000);
        head.drain(in, StandardCharsets.UTF_8);
        assertEquals(1000, head.text().length(), "头部捕获必须封顶在 maxChars");
        assertEquals(big.substring(0, 1000), head.text(), "保留的是输出头部且逐字一致");
        assertTrue(head.truncated(), "超过 maxChars 必须置截断标记");
        assertEquals(all.length, in.totalRead(), "超限后仍须把管道读空，不能让子进程堵在写管道上");
    }

    @Test
    void headAtExactCapIsNotMarkedTruncated() {
        ProcessOutputDrain.Head head = new ProcessOutputDrain.Head(5);
        head.drain(new java.io.ByteArrayInputStream(bytes("12345", StandardCharsets.UTF_8)),
                StandardCharsets.UTF_8);
        assertEquals("12345", head.text());
        assertFalse(head.truncated(), "恰好等于上限不算截断");
    }

    @Test
    void tailKeepsOnlyLastMaxChars() {
        String big = "0123456789".repeat(1000); // 10_000 字符
        ProcessOutputDrain.Tail tail = new ProcessOutputDrain.Tail(1000);
        tail.drain(new java.io.ByteArrayInputStream(bytes(big, StandardCharsets.UTF_8)),
                StandardCharsets.UTF_8);
        assertEquals(big.substring(big.length() - 1000), tail.text(), "尾部捕获保留最后 maxChars 个字符");
        assertEquals(1000, tail.text().length());
    }

    @Test
    void tailHandlesSingleChunkLargerThanCapacity() {
        // 一次读入的块比容量还大：只留块尾 cap 个字符
        String big = "abcdefghij".repeat(500); // 5000 字符
        ProcessOutputDrain.Tail tail = new ProcessOutputDrain.Tail(100);
        tail.drain(new java.io.ByteArrayInputStream(bytes(big, StandardCharsets.UTF_8)),
                StandardCharsets.UTF_8);
        assertEquals(big.substring(4900), tail.text());
        assertEquals(100, tail.text().length());
    }

    @Test
    void tailWrapsCorrectlyAcrossSingleByteReads() {
        String input = "abcdefghijklmnopqrstuvwxyz";
        byte[][] oneByOne = new byte[input.length()][];
        for (int i = 0; i < input.length(); i++) {
            oneByOne[i] = new byte[]{(byte) input.charAt(i)};
        }
        ProcessOutputDrain.Tail tail = new ProcessOutputDrain.Tail(7);
        tail.drain(new ChunkedInputStream(oneByOne), StandardCharsets.UTF_8);
        assertEquals(input.substring(input.length() - 7), tail.text(), "环形缓冲在 1 字节读边界下也要保序");
    }

    @Test
    void constructorsRejectNonPositiveCapacity() {
        assertThrows(IllegalArgumentException.class, () -> new ProcessOutputDrain.Head(0));
        assertThrows(IllegalArgumentException.class, () -> new ProcessOutputDrain.Head(-1));
        assertThrows(IllegalArgumentException.class, () -> new ProcessOutputDrain.Tail(0));
        assertThrows(IllegalArgumentException.class, () -> new ProcessOutputDrain.Tail(-5));
    }

    @Test
    void emptyStreamYieldsEmptyText() {
        ProcessOutputDrain.Head head = new ProcessOutputDrain.Head(10);
        head.drain(new java.io.ByteArrayInputStream(new byte[0]), StandardCharsets.UTF_8);
        assertEquals("", head.text());
        assertFalse(head.truncated());

        ProcessOutputDrain.Tail tail = new ProcessOutputDrain.Tail(10);
        tail.drain(new java.io.ByteArrayInputStream(new byte[0]), StandardCharsets.UTF_8);
        assertEquals("", tail.text());
    }

    @Test
    void drainClosesUnderlyingStream() {
        boolean[] closed = {false};
        InputStream in = new InputStream() {
            @Override
            public int read() throws IOException {
                return -1;
            }

            @Override
            public void close() {
                closed[0] = true;
            }
        };
        new ProcessOutputDrain.Head(10).drain(in, StandardCharsets.UTF_8);
        assertTrue(closed[0], "drain 必须负责关闭底层流（与三个调用点旧 drain 同口径）");
    }
}