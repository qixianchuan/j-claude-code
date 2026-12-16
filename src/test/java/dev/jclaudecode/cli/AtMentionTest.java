package dev.jclaudecode.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.jclaudecode.model.ContentBlock;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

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
    void invalidUtf8FarBeyondPreviewDoesNotBlockExpansion() throws Exception {
        // 第 21 批:旧实现 Files.readString 整读全文,前缀远处的坏字节会让 @file 直接不展开;
        // 有界前缀只读 MAX_FILE_CHARS+1 字符,应正常展开并给出截断提示。
        Path f = dir.resolve("big-bad-tail.txt");
        byte[] prefix = "y".repeat(20_000).getBytes(StandardCharsets.UTF_8);
        byte[] bytes = new byte[prefix.length + 4];
        System.arraycopy(prefix, 0, bytes, 0, prefix.length);
        bytes[prefix.length] = (byte) 0xFF;
        Files.write(f, bytes);

        String out = AtMention.expand(dir, "@big-bad-tail.txt");

        assertTrue(out.contains("引用文件 @big-bad-tail.txt"), "前缀可读就应展开: " + out);
        assertTrue(out.contains("y".repeat(AtMention.MAX_FILE_CHARS)), "应保留前缀正文");
        assertTrue(out.contains("超长已截断"), "应标记截断");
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

    // ---------- 图片附件(notes/385,阶段十一 G73) ----------

    private static void writeImage(Path file, int size) throws Exception {
        Files.write(file, size == 0 ? new byte[]{1, 2, 3} : new byte[size]);
    }

    @Test
    void imagePathBecomesAttachmentInsteadOfText() throws Exception {
        writeImage(dir.resolve("shot.png"), 0);

        AtMention.Expanded out = AtMention.expandWithImages(dir, "看 @shot.png 怎么错了");

        assertEquals(1, out.images().size(), "图片要成为附件");
        assertEquals("image/png", out.images().get(0).mediaType());
        assertEquals("shot.png", out.images().get(0).sourcePath());
        assertFalse(out.text().contains("@shot.png"), "token 应被替换成说明,不再留在文本里");
        assertTrue(out.text().contains("图片已附加"), out.text());
        assertTrue(out.text().contains("看 ") && out.text().contains("怎么错了"), "原话保留");
        assertTrue(out.warnings().isEmpty(), "正常路径不应有告警: " + out.warnings());
    }

    @Test
    void explicitImgPrefixWorksForAnyPath() throws Exception {
        writeImage(dir.resolve("shot.png"), 0);

        AtMention.Expanded out = AtMention.expandWithImages(dir, "看 @img:shot.png");

        assertEquals(1, out.images().size(), "显式 img: 前缀按图片处理");
    }

    @Test
    void unsupportedFormatIsRejectedWithReasonAndTokenKept() throws Exception {
        Files.writeString(dir.resolve("weird.dat"), "x");

        AtMention.Expanded out = AtMention.expandWithImages(dir, "看 @img:weird.dat");

        assertTrue(out.images().isEmpty(), "非白名单格式不附加");
        assertTrue(out.text().contains("@img:weird.dat"), "被拒时保留原 token: " + out.text());
        assertEquals(1, out.warnings().size(), String.valueOf(out.warnings()));
        assertTrue(out.warnings().get(0).contains("不支持的图片格式"), out.warnings().get(0));
    }

    @Test
    void oversizeImageIsRejectedWithReason() throws Exception {
        writeImage(dir.resolve("big.png"), AtMention.MAX_IMAGE_BYTES + 1);

        AtMention.Expanded out = AtMention.expandWithImages(dir, "@big.png");

        assertTrue(out.images().isEmpty(), "超限图片不附加");
        assertTrue(out.warnings().get(0).contains("5MB 上限"), out.warnings().get(0));
        assertTrue(out.text().contains("@big.png"), "被拒时保留原 token");
    }

    @Test
    void imageCountIsCappedPerMessage() throws Exception {
        StringBuilder input = new StringBuilder();
        for (int i = 0; i < AtMention.MAX_IMAGES + 1; i++) {
            writeImage(dir.resolve("shot" + i + ".png"), 0);
            input.append("@shot").append(i).append(".png ");
        }

        AtMention.Expanded out = AtMention.expandWithImages(dir, input.toString());

        assertEquals(AtMention.MAX_IMAGES, out.images().size(), "张数上限生效");
        assertEquals(1, out.warnings().size(), "超出的那张要有说明: " + out.warnings());
        assertTrue(out.warnings().get(0).contains("最多"), out.warnings().get(0));
    }

    @Test
    void textOnlyExpandNeverClaimsToAttachImages() throws Exception {
        // 纯文本入口(旧的 expand)没有附件通道:此时若替换成"已附加"就是谎报
        writeImage(dir.resolve("shot.png"), 0);

        String out = AtMention.expand(dir, "看 @shot.png");

        assertEquals("看 @shot.png", out, "纯文本入口应保持 token 原样");
    }

    @Test
    void imagesAndTextMentionsCoexist() throws Exception {
        writeImage(dir.resolve("shot.png"), 0);
        Files.writeString(dir.resolve("a.txt"), "AAA");

        AtMention.Expanded out = AtMention.expandWithImages(dir, "@a.txt 与 @shot.png");

        assertEquals(1, out.images().size());
        assertTrue(out.text().contains("AAA"), "文本引用照旧展开: " + out.text());
        assertTrue(out.text().contains("图片已附加"), out.text());
    }

    @Test
    void mentionPointingOutsideCwdIsNotExpanded() throws Exception {
        // R544(P1-4)：resolveSafely 旧实现只做 normalize、不判包含，等于把 cwd 边界整个绕过。
        // 放大路径真实存在：项目 .jclaudecode/commands/foo.md 里写 `@../../secrets.env`，
        // 用户敲 /foo 就会在**无权限提示、无信任门（ProjectTrust 只管 hooks/MCP）、无告警**
        // 的情况下把目录外文件灌进请求体（Skills 展开文本会二次进入 @ 解析）。
        Path parent = dir.toAbsolutePath().getParent();
        Path outside = parent.resolve("jcc-at-mention-secret.txt");
        Files.writeString(outside, "TOP-SECRET-MARKER");
        try {
            Files.writeString(dir.resolve("a.txt"), "LOCAL-OK");
            AtMention.Expanded out = AtMention.expandWithImages(dir,
                    "@a.txt 与 @../" + outside.getFileName());
            assertFalse(out.text().contains("TOP-SECRET-MARKER"),
                    "越界引用不得展开: " + out.text());
            assertTrue(out.text().contains("LOCAL-OK"), "区内引用仍要正常展开: " + out.text());
        } finally {
            Files.deleteIfExists(outside);
        }
    }
}
