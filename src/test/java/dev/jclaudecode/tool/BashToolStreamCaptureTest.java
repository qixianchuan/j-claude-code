package dev.jclaudecode.tool;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R520(notes/429):StreamCapture 的跨块解码正确性。
 *
 * <p>此前每个 8KB 字节块独立 {@code new String(bytes, charset)},多字节字符(GBK/UTF-8)
 * 恰好落在块边界时被劈成两半、各自解码成 U+FFFD —— 中文 Windows 的 native.encoding
 * 恰是 GBK,等于给 ShellRunner 精心选的字符集埋了固定几率的乱码点。改用
 * InputStreamReader 增量解码后,半字符跨块由 Reader 内部缓存,截断点也只落在字符边界。
 */
class BashToolStreamCaptureTest {

    /** 8KB 是旧实现的解码块大小:让双字节字符恰好横跨 8192 边界,旧实现必出 U+FFFD。 */
    private static final int LEGACY_CHUNK = 8192;

    @Test
    void multibyteCharSpanningChunkBoundaryStaysIntact() {
        Charset gbk = Charset.forName("GBK");
        byte[] zhong = "中".getBytes(gbk);
        assertEquals(2, zhong.length, "GBK 的 '中' 应是双字节,测试前提");

        // 8191 个 ASCII 之后放 '中'(0xD6 0xD0):第一个 8192 字节块以孤立的 0xD6 结尾,
        // 0xD0 落在下一块 —— 旧的按块独立解码会产出两个 U+FFFD,新的 Reader 不应如此。
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] padding = new byte[LEGACY_CHUNK - 1];
        Arrays.fill(padding, (byte) 'a');
        bytes.writeBytes(padding);
        bytes.writeBytes(zhong);
        bytes.writeBytes("尾部".getBytes(gbk));

        BashTool.StreamCapture capture = new BashTool.StreamCapture(
                new ByteArrayInputStream(bytes.toByteArray()), gbk);
        capture.run();

        String out = capture.capturedText();
        assertEquals("a中尾部", out.substring(out.length() - 4),
                "跨块多字节字符应完整解码");
        assertFalse(out.contains("\uFFFD"), "不应出现替换符(乱码点)");
    }

    @Test
    void capDropsTailAfterLimitAndMarksTruncated() {
        Charset ascii = Charset.forName("ISO-8859-1");
        // 上限 + 10 个字符:超过 DEFAULT_MAX_OUTPUT_CHARS 的尾部丢弃并标注
        byte[] over = new byte[(int) BashTool.DEFAULT_MAX_OUTPUT_CHARS + 10];
        Arrays.fill(over, (byte) 'x');

        BashTool.StreamCapture capture = new BashTool.StreamCapture(
                new ByteArrayInputStream(over), ascii);
        capture.run();

        assertEquals(BashTool.DEFAULT_MAX_OUTPUT_CHARS, capture.capturedText().length(),
                "捕获文本长度应恰好停在字符上限");
        assertTrue(capture.truncated(), "超限应置截断标记");
    }

    @Test
    void capBoundaryDoesNotSplitMultibyteChar() {
        Charset gbk = Charset.forName("GBK");
        byte[] zhong = "中".getBytes(gbk);
        // 上限-1 个 ASCII 后跟双字节字符:若截断点按"字节"算会只剩孤立 0xD6;
        // 现在丢弃只发生在解码后的字符上,'中' 要么整体保留要么整体丢弃。
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] padding = new byte[(int) BashTool.DEFAULT_MAX_OUTPUT_CHARS - 1];
        Arrays.fill(padding, (byte) 'a');
        bytes.writeBytes(padding);
        bytes.writeBytes(zhong);
        bytes.writeBytes("多出来的尾巴".getBytes(gbk));

        BashTool.StreamCapture capture = new BashTool.StreamCapture(
                new ByteArrayInputStream(bytes.toByteArray()), gbk);
        capture.run();

        String out = capture.capturedText();
        assertEquals(BashTool.DEFAULT_MAX_OUTPUT_CHARS, out.length(),
                "截断后长度应恰好等于上限(一个 '中' 字符)");
        assertTrue(out.endsWith("中"), "截断点应落在字符边界: ...a中,而不是半个字节");
        assertFalse(out.contains("\uFFFD"), "截断点不得劈开多字节字符");
        assertTrue(capture.truncated(), "有丢弃即标注");
    }
}
