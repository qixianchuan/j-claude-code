package dev.jclaudecode.net;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 专家复核(第 8 批后):「静默截断」语义不得探测第 {@code max+1} 字节。
 *
 * <p><b>缺陷</b>:第 8 批把 5 处平行实现统一到 {@link BoundedReads#readAtMost} 时,
 * 让 {@code readDiagnostic} / {@code readStringAndClose} 也走了「{@code max+1} 探测」
 * 的读取路径。但这两处只承诺「前 N 字节可用」,根本不关心后面还有没有数据 ——
 * 旧实现分别是 {@code readNBytes(max)} 与 {@code readNBytes(min(max, MAX_INT))},
 * <b>读满即返回</b>。改用 {@code max+1} 后,若流恰好发满 N 字节却不主动 EOF
 * (异常/恶意服务端用 chunked 发满上限后挂住),新实现会为那一个探测字节一直等到
 * 连接超时,而 {@code HttpRequest.timeout()} 在收到响应头后不再保护 body 阶段。
 *
 * <p>这里用「第 N+1 字节被请求就抛异常」的流把差异变成<b>确定性红</b>,
 * 而不是用会挂住 CI 的超时测试。
 */
class BoundedReadsPrefixTest {

    private static final int LIMIT = 800;

    /** 恰好 N 字节;任何「多读一个字节」的企图都当场暴露。 */
    private static final class NoProbeStream extends InputStream {
        private final byte[] data;
        private int pos;

        NoProbeStream(int n) {
            data = new byte[n];
            java.util.Arrays.fill(data, (byte) 'Z');
        }

        @Override
        public int read() {
            if (pos >= data.length) {
                throw new IllegalStateException("探测了第 N+1 字节");
            }
            return data[pos++] & 0xFF;
        }

        @Override
        public int read(byte[] b, int off, int len) {
            if (len == 0) {
                return 0; // InputStream 契约
            }
            if (pos >= data.length) {
                throw new IllegalStateException("探测了第 N+1 字节");
            }
            int n = Math.min(len, data.length - pos);
            System.arraycopy(data, pos, b, off, n);
            pos += n;
            return n;
        }
    }

    @Test
    void readDiagnosticDoesNotProbeOneByteBeyondLimit() {
        String text = BoundedReads.readDiagnostic(new NoProbeStream(LIMIT), LIMIT,
                StandardCharsets.UTF_8);
        assertEquals("Z".repeat(LIMIT), text,
                "错误响应体恰好等于上限时必须读满即返回,与旧 readLimited 逐字一致");
    }

    @Test
    void readStringAndCloseDoesNotProbeOneByteBeyondLimit() throws Exception {
        NoProbeStream in = new NoProbeStream(LIMIT);
        assertEquals("Z".repeat(LIMIT),
                BoundedReads.readStringAndClose(in, LIMIT, StandardCharsets.UTF_8));
    }

    /** 新增出口本身的正确性：读满即停、小流读到 EOF、非法上限拒绝。 */
    @Test
    void readPrefixStopsExactlyAtLimit() throws Exception {
        assertEquals("Z".repeat(LIMIT),
                BoundedReads.readPrefix(new NoProbeStream(LIMIT), LIMIT, StandardCharsets.UTF_8));
        assertEquals("abc", BoundedReads.readPrefix(
                new java.io.ByteArrayInputStream("abc".getBytes(StandardCharsets.UTF_8)),
                LIMIT, StandardCharsets.UTF_8));
        assertThrows(IllegalArgumentException.class, () -> BoundedReads.readPrefix(
                new java.io.ByteArrayInputStream(new byte[0]), 0, StandardCharsets.UTF_8));
    }

    /** 需要「是否超限」判定的调用点仍必须走 readAtMost(capped 语义不能被弱化)。 */
    @Test
    void readAtMostStillDetectsOneByteOverLimit() throws Exception {
        byte[] big = new byte[LIMIT + 1];
        java.util.Arrays.fill(big, (byte) 'Z');
        BoundedReads.CappedBytes r = BoundedReads.readAtMost(
                new java.io.ByteArrayInputStream(big), LIMIT);
        assertTrue(r.capped(), "超限即抛 / 413 / 截断提示三条语义依赖这个判定,不得改成不探测");
        assertEquals(LIMIT, r.payloadLength());
    }
}
