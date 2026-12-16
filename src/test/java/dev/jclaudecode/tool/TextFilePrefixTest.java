package dev.jclaudecode.tool;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 有界文本前缀读取出口(第 21 批):只读前 maxChars+1 个字符,足够调用方用 safeCut 截断
 * 且不劈开代理对;前缀之后的坏字节/大文件内容不会被整读。
 */
class TextFilePrefixTest {

    @TempDir
    Path dir;

    @Test
    void shortFileIsReturnedWholeWithoutTruncation() throws Exception {
        Path f = dir.resolve("short.txt");
        Files.writeString(f, "hello 世界", StandardCharsets.UTF_8);

        TextFilePrefix.Result r = TextFilePrefix.read(f, 100);

        assertEquals("hello 世界", r.text());
        assertFalse(r.truncated());
    }

    @Test
    void exactlyAtLimitIsNotTruncated() throws Exception {
        String content = "x".repeat(12);
        Path f = dir.resolve("exact.txt");
        Files.writeString(f, content, StandardCharsets.UTF_8);

        TextFilePrefix.Result r = TextFilePrefix.read(f, 12);

        assertEquals(content, r.text());
        assertFalse(r.truncated());
    }

    @Test
    void oneOverLimitReturnsLimitPlusOneLookaheadAndMarksTruncated() throws Exception {
        String content = "x".repeat(12) + "Z" + "tail-should-not-be-read";
        Path f = dir.resolve("over.txt");
        Files.writeString(f, content, StandardCharsets.UTF_8);

        TextFilePrefix.Result r = TextFilePrefix.read(f, 12);

        assertTrue(r.truncated());
        assertEquals(13, r.text().length(), "截断时保留 maxChars+1 字符供 safeCut 判断代理对边界");
        assertEquals("x".repeat(12) + "Z", r.text());
        assertFalse(r.text().contains("tail"));
    }

    @Test
    void lookaheadCarriesLowSurrogateWhenPairStraddlesLimit() throws Exception {
        int limit = 5;
        String content = "abcd\uD83D\uDE00tail"; // a b c d + 代理对(emoji)+ tail
        Path f = dir.resolve("surrogate.txt");
        Files.writeString(f, content, StandardCharsets.UTF_8);

        TextFilePrefix.Result r = TextFilePrefix.read(f, limit);

        assertTrue(r.truncated());
        assertEquals(limit + 1, r.text().length());
        assertEquals('\uD83D', r.text().charAt(limit - 1));
        assertEquals('\uDE00', r.text().charAt(limit));
        // 调用方用 safeCut 截到 limit 时必须回退,不留下孤立高位代理
        String cut = TruncateService.safeCut(r.text(), limit);
        assertEquals("abcd", cut);
        assertTrue(StandardCharsets.UTF_8.newEncoder().canEncode(cut),
                "截断结果必须可编码,不能含孤立代理");
    }

    @Test
    void invalidUtf8BeyondPrefixDoesNotFailOrReadWholeFile() throws Exception {
        byte[] valid = "a".repeat(20_000).getBytes(StandardCharsets.UTF_8);
        byte[] bytes = new byte[valid.length + 5];
        System.arraycopy(valid, 0, bytes, 0, valid.length);
        bytes[valid.length] = (byte) 0xFF; // 前缀远处才出现非法 UTF-8
        Path f = dir.resolve("huge-bad-after-prefix.txt");
        Files.write(f, bytes);

        // 旧实现 Files.readString 会因整读全文而抛 MalformedInputException;
        // 有界前缀只读前 101 字符,不该受后续坏字节影响
        TextFilePrefix.Result r = TextFilePrefix.read(f, 100);

        assertTrue(r.truncated());
        assertEquals("a".repeat(101), r.text());
        // 对照:整读全文的旧口径在同一文件上会失败
        assertThrows(MalformedInputException.class,
                () -> Files.readString(f, StandardCharsets.UTF_8));
    }

    @Test
    void invalidUtf8WithinPrefixStillThrowsMalformedInput() throws Exception {
        Path f = dir.resolve("bad-at-start.bin");
        Files.write(f, new byte[]{(byte) 0xFF, 'a', 'b'});

        assertThrows(IOException.class, () -> TextFilePrefix.read(f, 10),
                "前缀内非法 UTF-8 保持原口径:抛 MalformedInputException(IOException)");
    }

    @Test
    void negativeLimitIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> TextFilePrefix.read(dir.resolve("whatever.txt"), -1));
    }
}