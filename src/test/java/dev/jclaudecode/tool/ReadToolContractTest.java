package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 36 批：ReadTool 契约与边界补测。
 *
 * <p>此前定向 PIT 64 变异仅 32 killed（50%）、无覆盖 9：目录清单（排序/文件与目录前缀/200 条上限/根目录回退）
 * 完全未测，流式预算边界、1M 精确边界、窗口 offset/limit 边界、剩余行数、markRead 指纹均无判别断言。
 */
class ReadToolContractTest {

    @TempDir
    Path dir;

    private static ObjectNode input(String path) {
        return JsonNodeFactory.instance.objectNode().put("file_path", path);
    }

    private static ObjectNode input(String path, long offset, long limit) {
        ObjectNode node = JsonNodeFactory.instance.objectNode().put("file_path", path);
        node.put("offset", offset);
        node.put("limit", limit);
        return node;
    }

    @Test
    void directoryListingSortedClassifiesEntriesAndHeader() throws Exception {
        Files.writeString(dir.resolve("b.txt"), "b", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("a.txt"), "a", StandardCharsets.UTF_8);
        Files.createDirectory(dir.resolve("d"));

        ToolResult result = new ReadTool().invoke(new ToolContext(dir), input("."));
        String expected = "### " + dir.getFileName() + "/\nfile a.txt\nfile b.txt\ndir  d\n";
        assertEquals(expected, result.content(), "目录条目按文件名排序并标注 dir/file 前缀");
    }

    @Test
    void directoryListingCapsAt200Entries() throws Exception {
        for (int i = 0; i < 205; i++) {
            Files.writeString(dir.resolve(String.format("f%03d.txt", i)), "x", StandardCharsets.UTF_8);
        }
        ToolResult result = new ReadTool().invoke(new ToolContext(dir), input("."));
        String content = result.content();
        assertTrue(content.contains("…(条目过多,仅显示前 200 个)"), content);
        long entries = content.lines().filter(l -> l.startsWith("file ")).count();
        assertEquals(200, entries, "最多输出 200 条");
        assertFalse(content.contains("f204.txt"), content);
    }

    @Test
    void directoryListingOnFilesystemRootUsesRootString() throws Exception {
        Path root = dir.toAbsolutePath().getRoot();
        ToolResult result = new ReadTool().invoke(new ToolContext(root), input(root.toString()));
        assertTrue(result.content().startsWith("### " + root + "/\n"),
                "根目录 getFileName()==null 时应回退为 root.toString(): " + result.content().substring(0, 40));
    }

    @Test
    void permissionAskerFalseDeniesAndDirectoryOutsideCwdListsAfterConsent() throws Exception {
        Path outsideFile = dir.getParent().resolve("outside-deny2-" + System.nanoTime() + ".txt");
        Path outsideDir = Files.createTempDirectory(dir.getParent(), "outside-dir-");
        try {
            Files.writeString(outsideFile, "secret", StandardCharsets.UTF_8);
            Files.writeString(outsideDir.resolve("x.txt"), "x", StandardCharsets.UTF_8);

            ToolException denied = assertThrows(ToolException.class, () -> new ReadTool().invoke(
                    new ToolContext(dir, new FileStateCache(), (name, in, reason) -> false),
                    input(outsideFile.toString())));
            assertTrue(denied.getMessage().contains("工作目录之外"), denied.getMessage());

            ToolResult listed = new ReadTool().invoke(
                    new ToolContext(dir, new FileStateCache(), (name, in, reason) -> true),
                    input(outsideDir.toString()));
            assertTrue(listed.content().startsWith("### " + outsideDir.getFileName() + "/\n"),
                    listed.content());
            assertTrue(listed.content().contains("file x.txt"), listed.content());
        } finally {
            Files.deleteIfExists(outsideFile);
            Files.deleteIfExists(outsideDir.resolve("x.txt"));
            Files.deleteIfExists(outsideDir);
        }
    }

    @Test
    void limitOnlyIsWindowedAndNonPositiveLimitMeansAllRemaining() throws Exception {
        Files.writeString(dir.resolve("a.txt"), "l1\nl2\nl3\nl4\nl5\n", StandardCharsets.UTF_8);
        ReadTool tool = new ReadTool();

        ToolResult two = tool.invoke(new ToolContext(dir),
                JsonNodeFactory.instance.objectNode().put("file_path", "a.txt").put("limit", 2));
        assertTrue(two.content().contains("     1\tl1"), two.content());
        assertTrue(two.content().contains("     2\tl2"), two.content());
        assertFalse(two.content().contains("l3"), two.content());
        assertTrue(two.content().contains("剩余 3 行未显示"), two.content());

        for (long badLimit : new long[]{0, -3}) {
            ToolResult all = tool.invoke(new ToolContext(dir), input("a.txt", 1, badLimit));
            assertTrue(all.content().contains("     1\tl1"), "limit=" + badLimit + ": " + all.content());
            assertTrue(all.content().contains("     5\tl5"), "limit=" + badLimit + ": " + all.content());
            assertFalse(all.content().contains("剩余"), "limit<=0 应视为不限: " + all.content());
        }
    }

    @Test
    void windowOffsetAndLimitBoundaries() throws Exception {
        Files.writeString(dir.resolve("a.txt"), "l1\nl2\nl3\nl4\nl5\n", StandardCharsets.UTF_8);
        ReadTool tool = new ReadTool();

        ToolResult lastLine = tool.invoke(new ToolContext(dir), input("a.txt", 5, 1));
        assertTrue(lastLine.content().contains("     5\tl5"), lastLine.content());
        assertFalse(lastLine.content().contains("起始行超出"), "offset==lineCount 不应报越界: " + lastLine.content());

        ToolResult hugeLimit = tool.invoke(new ToolContext(dir), input("a.txt", 2, Long.MAX_VALUE - 2));
        assertTrue(hugeLimit.content().contains("     2\tl2"), hugeLimit.content());
        assertTrue(hugeLimit.content().contains("     5\tl5"), hugeLimit.content());
        assertFalse(hugeLimit.content().contains("起始行超出"), hugeLimit.content());

        ToolResult window = tool.invoke(new ToolContext(dir), input("a.txt", 2, 2));
        assertTrue(window.content().contains("     2\tl2"), window.content());
        assertTrue(window.content().contains("     3\tl3"), window.content());
        assertFalse(window.content().contains("     4\tl4"), window.content());
        assertTrue(window.content().contains("…(剩余 2 行未显示)"), window.content());

        ToolResult clamped = tool.invoke(new ToolContext(dir), input("a.txt", -5, 1));
        assertTrue(clamped.content().contains("     1\tl1"), "负 offset 夹紧到 1: " + clamped.content());
    }

    @Test
    void exactOneMillionOutputBoundaryNotTruncated() throws Exception {
        String name = "exact.txt";
        Path file = dir.resolve(name);
        String header = "### " + name + " (1 行)\n";
        int lineLen = 1_000_000 - header.length() - 1;
        Files.writeString(file, "a".repeat(lineLen), StandardCharsets.UTF_8);

        ToolResult result = new ReadTool().invoke(new ToolContext(dir), input(name));
        assertEquals(1_000_000, result.content().length(), "恰等于 1M 不应截断");
        assertFalse(result.content().contains("文件过大"), result.content().substring(0, 30));
    }

    @Test
    void singleHugeLineOverLimitTruncatedAndMarked() throws Exception {
        Files.writeString(dir.resolve("huge.txt"), "a".repeat(1_100_000), StandardCharsets.UTF_8);
        ToolResult result = new ReadTool().invoke(new ToolContext(dir), input("huge.txt"));
        assertTrue(result.content().contains("已截断"), "应带截断标注");
        assertTrue(result.content().length() <= 1_000_020,
                "最终长度应约 1M，实际 " + result.content().length());
    }

    @Test
    void streamingBudgetBoundaryAcceptsExactAndRejectsOneCharOver() throws Exception {
        // 第一行恰使 used+len+1==预算(999800)：应被接受，下一行触发哨兵 → 至少 1 行
        Path exact = dir.resolve("budget-exact.txt");
        Files.writeString(exact, "a".repeat(999_799) + "\n" + "b".repeat(1_000_201) + "\n",
                StandardCharsets.UTF_8);
        assertTrue(Files.size(exact) > 2_000_000, "测试前置：超过流式阈值");
        String exactHeader = "### budget-exact.txt (至少 1 行)\n";
        ToolResult exactResult = new ReadTool().invoke(new ToolContext(dir), input("budget-exact.txt"));
        assertTrue(exactResult.content().startsWith(exactHeader),
                "恰等于预算应接受本行: " + exactResult.content());
        assertFalse(exactResult.content().contains("jcc-read-stopped"), "哨兵不得泄漏到输出");

        // 第一行多 1 字符(999800)：used+len+1 超预算 → 立即哨兵 → 至少 0 行
        Path over = dir.resolve("budget-over.txt");
        Files.writeString(over, "a".repeat(999_800) + "\n" + "b".repeat(1_000_201) + "\n",
                StandardCharsets.UTF_8);
        ToolResult overResult = new ReadTool().invoke(new ToolContext(dir), input("budget-over.txt"));
        assertTrue(overResult.content().startsWith("### budget-over.txt (至少 0 行)\n"),
                "超预算 1 字符应直接收手: " + overResult.content());
    }

    @Test
    void streamingThresholdExactBoundaryIsNonStreaming() throws Exception {
        Path file = dir.resolve("threshold.txt");
        Files.writeString(file, "x".repeat(2_000_000), StandardCharsets.UTF_8);
        assertEquals(2_000_000, Files.size(file));
        ToolResult result = new ReadTool().invoke(new ToolContext(dir), input("threshold.txt"));
        assertTrue(result.content().startsWith("### threshold.txt (1 行)\n"),
                "恰好 2M 字节不应走流式路径: " + result.content());
        assertFalse(result.content().contains("至少"), result.content());
    }

    @Test
    void hugeFirstLineStreamingHeaderAndWindowOutOfRange() throws Exception {
        Path file = dir.resolve("huge-line.txt");
        Files.writeString(file, "a".repeat(2_000_000) + "\n", StandardCharsets.UTF_8);
        ReadTool tool = new ReadTool();

        ToolResult plain = tool.invoke(new ToolContext(dir), input("huge-line.txt"));
        assertTrue(plain.content().startsWith("### huge-line.txt (至少 0 行)\n"),
                plain.content());
        assertFalse(plain.content().contains("jcc-read-stopped"), "哨兵不得泄漏");
        assertTrue(plain.content().contains("已截断"), plain.content());

        ToolResult window = tool.invoke(new ToolContext(dir), input("huge-line.txt", 5, 1));
        assertTrue(window.content().contains("(起始行超出本次已读范围)"), window.content());
        assertTrue(window.content().contains("文件过大,仅读取到第 0 行"), window.content());
        assertTrue(window.content().contains("已截断"), window.content());
    }

    @Test
    void markReadRecordsSizeAndFingerprintInSharedCache() throws Exception {
        Path file = dir.resolve("cache.txt");
        Files.writeString(file, "hello-cache", StandardCharsets.UTF_8);
        FileStateCache cache = new FileStateCache();
        new ReadTool().invoke(new ToolContext(dir, cache), input("cache.txt"));
        FileStateCache.FileState state = cache.get(file);
        assertNotNull(state, "读取成功后应登记文件状态");
        assertEquals(Files.size(file), state.size());
        assertEquals(FileFingerprint.sha256OfFile(file), state.contentHash());
    }
}