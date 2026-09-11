package dev.jclaudecode.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @文件引用展开(notes/373,阶段十 G61):
 * 存在才展开、超限截断、二进制不展开、非文件 @ 原样保留、无命中逐字不变。
 */
class AtMentionTest {

    @TempDir
    Path dir;

    @Test
    void expandsExistingFileWithHeader() throws Exception {
        Files.writeString(dir.resolve("a.txt"), "hello-content", StandardCharsets.UTF_8);

        String out = AtMention.expand(dir, "看看 @a.txt 怎么改");

        // @token 被替换为引用块,两侧文本保留
        assertTrue(out.startsWith("看看 "), "token 前的文本保留");
        assertTrue(out.contains("怎么改"), "token 后的文本保留");
        assertTrue(out.contains("引用文件 @a.txt"));
        assertTrue(out.contains("hello-content"));
        assertTrue(out.contains("引用结束"));
    }

    @Test
    void leavesUnknownMentionsUntouched() {
        String input = "发给我 @someone 或邮箱 a@b.com";
        assertEquals(input, AtMention.expand(dir, input), "目标不是存在的文件就原样保留");
    }

    @Test
    void inputWithoutAtIsByteIdentical() {
        String input = "普通输入,没有引用";
        assertEquals(input, AtMention.expand(dir, input));
    }

    @Test
    void oversizedFileIsTruncatedWithReadHint() throws Exception {
        Files.writeString(dir.resolve("big.txt"), "y".repeat(AtMention.MAX_FILE_CHARS + 300));

        String out = AtMention.expand(dir, "@big.txt");

        assertFalse(out.contains("y".repeat(AtMention.MAX_FILE_CHARS + 100)), "超限必须截断");
        assertTrue(out.contains("超长已截断"));
        assertTrue(out.contains("Read 工具读取"));
    }

    @Test
    void binaryFileIsNotExpanded() throws Exception {
        Files.write(dir.resolve("raw.bin"), new byte[]{(byte) 0xFF, (byte) 0xFE, 0x00});

        String input = "看 @raw.bin";
        assertEquals(input, AtMention.expand(dir, input), "读不出文本的文件不展开,保留 @token");
    }

    @Test
    void multipleMentionsAllExpand() throws Exception {
        Files.writeString(dir.resolve("a.txt"), "AAA");
        Files.writeString(dir.resolve("b.txt"), "BBB");

        String out = AtMention.expand(dir, "@a.txt 和 @b.txt");

        assertTrue(out.contains("AAA"));
        assertTrue(out.contains("BBB"));
    }
}
