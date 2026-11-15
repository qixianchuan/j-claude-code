package dev.jclaudecode.net;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 8 批:{@link BoundedReads} 作为全仓唯一字节级有界读取原语的验收。
 *
 * <p>重点钉住三条容易被"顺手优化"改坏的性质:
 * <ol>
 *   <li><b>恰好等于上限不算超限</b>,且底层不多读一个字节;</li>
 *   <li><b>多读的那 1 个探测字节只参与判定,绝不进有效负载</b>;</li>
 *   <li><b>{@code Long.MAX_VALUE} 上限不能把正常响应静默读成空串</b>
 *       (第 7 批附录 B 发现 1 的 P1,钳位必须在 long 域完成再加 1)。</li>
 * </ol>
 */
class BoundedReadsTest {

    private static final int LIMIT = 4096;

    /** 确定性记录底层真实读取量 —— 不靠自报,也不靠 GC 采样内存峰值。 */
    private static final class CountingInputStream extends InputStream {
        private final byte[] data;
        private int pos;
        int totalRead;
        boolean closed;

        CountingInputStream(byte[] data) {
            this.data = data;
        }

        @Override
        public int read() {
            if (pos >= data.length) {
                return -1;
            }
            totalRead++;
            return data[pos++] & 0xFF;
        }

        @Override
        public int read(byte[] b, int off, int len) {
            if (pos >= data.length) {
                return -1;
            }
            int n = Math.min(len, data.length - pos);
            System.arraycopy(data, pos, b, off, n);
            pos += n;
            totalRead += n;
            return n;
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    @Test
    void exactLimitIsNotCappedAndReadsNoExtraByte() throws IOException {
        String text = "A".repeat(LIMIT);
        CountingInputStream in = new CountingInputStream(text.getBytes(StandardCharsets.UTF_8));

        BoundedReads.CappedBytes result = BoundedReads.readAtMost(in, LIMIT);

        assertFalse(result.capped(), "恰好等于上限是合法负载");
        assertEquals(LIMIT, result.payloadLength());
        assertEquals(text, result.text(StandardCharsets.UTF_8));
        assertEquals(LIMIT, in.totalRead, "读完即 EOF,不应多读");
        assertFalse(in.closed, "readAtMost 不接管流的关闭");
    }

    @Test
    void oneByteOverIsCappedAndProbeByteNeverEntersPayload() throws IOException {
        byte[] big = "B".repeat(LIMIT + 500).getBytes(StandardCharsets.UTF_8);
        CountingInputStream in = new CountingInputStream(big);

        BoundedReads.CappedBytes result = BoundedReads.readAtMost(in, LIMIT);

        assertTrue(result.capped(), "超 1 字节即必须判超限");
        assertEquals(LIMIT + 1, result.bytes().length, "只读 上限+1 个探测字节");
        assertEquals(LIMIT, result.payloadLength(), "探测字节不得进有效负载");
        assertEquals("B".repeat(LIMIT), result.text(StandardCharsets.UTF_8));
        assertEquals(LIMIT, result.payload().length);
        assertEquals(LIMIT + 1, in.totalRead, "边读边停,不得全量入堆");
    }

    @Test
    void longMaxValueLimitKeepsSmallBodyIntact() throws IOException {
        String text = "逐字-é中-café-汉字-OK";
        CountingInputStream in = new CountingInputStream(text.getBytes(StandardCharsets.UTF_8));

        BoundedReads.CappedBytes result = BoundedReads.readAtMost(in, Long.MAX_VALUE);

        assertFalse(result.capped());
        assertEquals(text, result.text(StandardCharsets.UTF_8),
                "Long.MAX_VALUE 上限下,+1 若先溢出会把 cap 钳成 0,任何正常响应都变空串");
    }

    @Test
    void utf8MultibyteBodyIsCappedByBytesNotChars() throws IOException {
        String text = "é中é中é中";
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        assertTrue(bytes.length > 5);

        BoundedReads.CappedBytes result = BoundedReads.readAtMost(
                new ByteArrayInputStream(bytes), 5);

        assertTrue(result.capped());
        assertEquals(5, result.payloadLength(), "上限按字节计,不按字符计");
        assertEquals(new String(bytes, 0, 5, StandardCharsets.UTF_8),
                result.text(StandardCharsets.UTF_8));
    }

    @Test
    void readStringAndCloseClosesTheStream() throws IOException {
        CountingInputStream in = new CountingInputStream("hello".getBytes(StandardCharsets.UTF_8));

        assertEquals("hello", BoundedReads.readStringAndClose(in, 100, StandardCharsets.UTF_8));
        assertTrue(in.closed, "WebFetchTool 依赖这一层关流语义");
    }

    @Test
    void readDiagnosticConvertsIoFailureIntoTextInsteadOfThrowing() {
        InputStream broken = new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("模拟断流");
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                throw new IOException("模拟断流");
            }
        };

        String text = BoundedReads.readDiagnostic(broken, 800, StandardCharsets.UTF_8);

        assertTrue(text.contains("读取响应体失败"), "诊断信息优先于异常链完整性: " + text);
        assertTrue(text.contains("模拟断流"), text);
    }

    @Test
    void nonPositiveLimitIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> BoundedReads.readAtMost(new ByteArrayInputStream(new byte[0]), 0));
        assertThrows(IllegalArgumentException.class,
                () -> BoundedReads.readAtMost(new ByteArrayInputStream(new byte[0]), -1));
    }
}
