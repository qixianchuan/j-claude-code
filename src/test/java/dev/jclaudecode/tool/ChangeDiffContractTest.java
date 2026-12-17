package dev.jclaudecode.tool;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 39 批：ChangeDiff 契约与边界补测。
 *
 * <p>此前定向 PIT 122 变异 74 killed（61%）、强度 62%：render/summary 合计、
 * diffLines 前后缀/空侧/LCS 多行、compress 头中尾折叠与 2*context+1 边界、
 * 400 行截断边界、基线快照缺失、renderFile 选择第二文件/未知文件等均缺判别断言。
 */
class ChangeDiffContractTest {

    @TempDir
    Path dir;

    @Test
    void renderTotalsAndSummaryTotals() throws Exception {
        Path a = dir.resolve("a.txt");
        Path b = dir.resolve("b.txt");
        Files.writeString(a, "a\nb\n", StandardCharsets.UTF_8);
        Files.writeString(b, "1\n", StandardCharsets.UTF_8);
        Checkpoints cp = new Checkpoints(dir);
        cp.record("Edit", List.of(a, b));
        Files.writeString(a, "a\nX\n", StandardCharsets.UTF_8);
        Files.writeString(b, "1\n2\n3\n", StandardCharsets.UTF_8);

        String listing = ChangeDiff.render(dir, cp);
        assertTrue(listing.contains("  a.txt  +1 -1"), listing);
        assertTrue(listing.contains("  b.txt  +2 -0"), listing);
        assertTrue(listing.contains("  合计 +3 -1"), listing);

        assertEquals("本会话 2 个文件变更(+3 -1)— REPL /diff 看明细",
                ChangeDiff.summary(dir, cp));
    }

    @Test
    void renderFileSelectsRequestedFileAndUnknownTargetMessage() throws Exception {
        Path a = dir.resolve("a.txt");
        Path b = dir.resolve("b.txt");
        Files.writeString(a, "old-a\n", StandardCharsets.UTF_8);
        Files.writeString(b, "old-b\n", StandardCharsets.UTF_8);
        Checkpoints cp = new Checkpoints(dir);
        cp.record("Edit", List.of(a, b));
        Files.writeString(a, "new-a\n", StandardCharsets.UTF_8);
        Files.writeString(b, "new-b\n", StandardCharsets.UTF_8);

        String detail = ChangeDiff.renderFile(dir, cp, "b.txt");
        assertTrue(detail.startsWith("b.txt  +1 -1"), detail);
        assertTrue(detail.contains("-old-b"), detail);
        assertTrue(detail.contains("+new-b"), detail);
        assertFalse(detail.contains("a.txt"), "不得返回第一个文件: " + detail);
        assertFalse(detail.contains("(null"), "正常 note=null 时不得输出 (null): " + detail);

        assertEquals("(本会话没有改过 nope.txt;/diff 查看变更清单)",
                ChangeDiff.renderFile(dir, cp, "nope.txt"));
    }

    @Test
    void normalizeNullOrBlankReturnsEmptyAndFallbackKeepsText() {
        assertEquals("", ChangeDiff.normalize(dir, null));
        assertEquals("", ChangeDiff.normalize(dir, "   "));
        assertEquals("a*b", ChangeDiff.normalize(dir, "  a*b  "), "非法路径形态退回 strip 后原文");
    }

    @Test
    void diffLinesPrefixSuffixInsertionDeletionAndLcs() {
        assertEquals(List.of(" a", " b"), ChangeDiff.diffLines("a\nb\n", "a\nb\n"),
                "全等文件：全部作为上下文");
        assertEquals(List.of("-x", "+z", " y"), ChangeDiff.diffLines("x\ny\n", "z\ny\n"),
                "仅公共后缀");
        assertEquals(List.of(" a", "-b", " c"), ChangeDiff.diffLines("a\nb\nc\n", "a\nc\n"),
                "纯删除");
        assertEquals(List.of(" a", "+b", " c"), ChangeDiff.diffLines("a\nc\n", "a\nb\nc\n"),
                "纯插入");
        assertEquals(List.of(" a", "-b", " c", " d", "+f", " e"),
                ChangeDiff.diffLines("a\nb\nc\nd\ne\n", "a\nc\nd\nf\ne\n"),
                "多行 LCS 保留公共 c/d 上下文");
    }

    @Test
    void compressContextBoundaryAndHeadMidTailFolding() {
        assertEquals(List.of(), ChangeDiff.compress(List.of(), 3));

        List<String> seven = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            seven.add(" c" + i);
        }
        assertEquals(seven, ChangeDiff.compress(seven, 3), "run==2*context+1 不折叠");

        List<String> eight = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            eight.add(" c" + i);
        }
        assertEquals(List.of(" …(8 行未改)"), ChangeDiff.compress(eight, 3),
                "头尾同为上下文：整段折成一行");

        List<String> headRun = new ArrayList<>(eight);
        headRun.add("+add");
        assertEquals(List.of(" …(5 行未改)", " c5", " c6", " c7", "+add"),
                ChangeDiff.compress(headRun, 3), "头部上下文：省略前段保留后 context 行");

        List<String> tailRun = new ArrayList<>();
        tailRun.add("+add");
        tailRun.addAll(eight);
        assertEquals(List.of("+add", " c0", " c1", " c2", " …(5 行未改)"),
                ChangeDiff.compress(tailRun, 3), "尾部上下文：保留前 context 行省略后段");

        List<String> midRun = new ArrayList<>();
        midRun.add("-a");
        for (int i = 0; i < 10; i++) {
            midRun.add(" c" + i);
        }
        midRun.add("+b");
        assertEquals(List.of("-a", " c0", " c1", " c2", " …(4 行未改)", " c7", " c8", " c9", "+b"),
                ChangeDiff.compress(midRun, 3), "中间上下文：两侧各留 context 行");

        assertEquals(List.of("-a", "+b"), ChangeDiff.compress(List.of("-a", "+b"), 3),
                "无上下文行时原样返回");
    }

    @Test
    void binaryCurrentFileIsReportedAsSkip() throws Exception {
        Path file = dir.resolve("bin.dat");
        Files.writeString(file, "text\n", StandardCharsets.UTF_8);
        Checkpoints cp = new Checkpoints(dir);
        cp.record("Edit", List.of(file));
        Files.write(file, new byte[]{(byte) 0xFF, (byte) 0xFE, 0x00, 0x41});

        String detail = ChangeDiff.renderFile(dir, cp, "bin.dat");
        assertTrue(detail.contains("二进制或非 UTF-8,跳过行对照"), detail);
    }

    @Test
    void exactly400OutputLinesNotTruncated() throws Exception {
        Path file = dir.resolve("lines400.txt");
        Files.writeString(file, oldBlock(200), StandardCharsets.UTF_8);
        Checkpoints cp = new Checkpoints(dir);
        cp.record("Edit", List.of(file));
        Files.writeString(file, newBlock(200), StandardCharsets.UTF_8);

        String detail = ChangeDiff.renderFile(dir, cp, "lines400.txt");
        assertTrue(detail.startsWith("lines400.txt  +200 -200"), detail.substring(0, 40));
        assertFalse(detail.contains("输出已截断"), "恰 400 行不应截断");
        assertFalse(detail.contains("(null"), detail.substring(0, 80));
    }

    @Test
    void over400OutputLinesTruncatedWithNoteInListAndFile() throws Exception {
        Path file = dir.resolve("lines402.txt");
        Files.writeString(file, oldBlock(201), StandardCharsets.UTF_8);
        Checkpoints cp = new Checkpoints(dir);
        cp.record("Edit", List.of(file));
        Files.writeString(file, newBlock(201), StandardCharsets.UTF_8);

        String listing = ChangeDiff.render(dir, cp);
        assertTrue(listing.contains("lines402.txt  +201 -201"), listing);
        String detail = ChangeDiff.renderFile(dir, cp, "lines402.txt");
        assertTrue(detail.contains("(输出已截断,仅显示前 400 行)"), detail.substring(0, 80));
        long diffLines = detail.lines().filter(l -> l.startsWith("  +") || l.startsWith("  -")).count();
        assertEquals(400, diffLines, "只保留前 400 行 diff");
    }

    @Test
    void diffLinesFallsBackToBlockForHugeCellProduct() {
        StringBuilder oldText = new StringBuilder();
        StringBuilder newText = new StringBuilder();
        for (int i = 0; i < 2001; i++) {
            String oldLine = i == 0 ? "OLD-0" : i == 1000 ? "COMMON" : "old-" + i;
            String newLine = i == 0 ? "NEW-0" : i == 1000 ? "COMMON" : "new-" + i;
            oldText.append(oldLine).append('\n');
            newText.append(newLine).append('\n');
        }
        List<String> lines = ChangeDiff.diffLines(oldText.toString(), newText.toString());
        assertEquals(4002, lines.size(), "超过 MAX_CELLS 走块级对照：全部 - 再全部 +");
        assertEquals("-OLD-0", lines.get(0));
        assertEquals("-COMMON", lines.get(1000));
        assertEquals("-old-2000", lines.get(2000));
        assertEquals("+NEW-0", lines.get(2001));
        assertEquals("+new-2000", lines.get(4001));
        assertTrue(lines.stream().noneMatch(l -> l.startsWith(" ")),
                "块级对照不含上下文行（即使存在公共行）");
    }

    @Test
    void diffLinesExactMaxCellsStillUsesLcsPath() {
        StringBuilder oldText = new StringBuilder();
        StringBuilder newText = new StringBuilder();
        for (int i = 0; i < 2000; i++) {
            String oldLine = i == 0 ? "OLD-0" : i == 1000 ? "COMMON" : "old-" + i;
            String newLine = i == 0 ? "NEW-0" : i == 1000 ? "COMMON" : "new-" + i;
            oldText.append(oldLine).append('\n');
            newText.append(newLine).append('\n');
        }

        List<String> lines = ChangeDiff.diffLines(oldText.toString(), newText.toString());
        assertTrue(lines.contains(" COMMON"), "恰 4,000,000 单元仍走 LCS，保留公共上下文: "
                + lines.stream().filter(l -> l.contains("COMMON")).toList());
        assertTrue(lines.contains("-OLD-0"), "首行无公共前缀，不得被 trim 掉");
        assertTrue(lines.contains("+NEW-0"));
    }

    private static String oldBlock(int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            sb.append("old-").append(i).append('\n');
        }
        return sb.toString();
    }

    private static String newBlock(int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            sb.append("new-").append(i).append('\n');
        }
        return sb.toString();
    }
}