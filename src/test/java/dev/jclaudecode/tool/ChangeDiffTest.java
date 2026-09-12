package dev.jclaudecode.tool;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 会话视角变更预览(notes/384,阶段十一 G72)。
 *
 * <p>端到端部分刻意走"真写文件 → 真建检查点 → 真改文件 → 真算 diff"这条链,
 * 因为 {@code /diff} 的价值全在这条链串起来能不能用:快照相对路径、当前文件读取、
 * 删除场景、改回原样场景,任何一环断了它都会给出误导性的结论。
 */
class ChangeDiffTest {

    @TempDir
    Path dir;

    // ---------- 行级对照 ----------

    @Test
    void diffLinesMarksAddsAndRemoves() {
        List<String> lines = ChangeDiff.diffLines("a\nb\nc\n", "a\nX\nc\n");

        assertEquals(List.of(" a", "-b", "+X", " c"), lines);
    }

    @Test
    void diffLinesTrimsCommonPrefixAndSuffix() {
        StringBuilder oldText = new StringBuilder();
        StringBuilder newText = new StringBuilder();
        for (int i = 0; i < 50; i++) {
            oldText.append("context-").append(i).append('\n');
            newText.append("context-").append(i).append('\n');
        }
        oldText.append("OLD\n");
        newText.append("NEW\n");

        List<String> lines = ChangeDiff.diffLines(oldText.toString(), newText.toString());

        assertEquals(50 + 2 + 0, lines.size(), "公共前后缀各自作为上下文保留,只夹出一对 +/-");
        assertTrue(lines.contains("-OLD"));
        assertTrue(lines.contains("+NEW"));
    }

    @Test
    void compressFoldsDistantContextButKeepsChanges() {
        List<String> lines = new java.util.ArrayList<>();
        for (int i = 0; i < 30; i++) {
            lines.add(" ctx-" + i);
        }
        lines.add("+added");
        for (int i = 0; i < 30; i++) {
            lines.add(" tail-" + i);
        }

        List<String> out = ChangeDiff.compress(lines, ChangeDiff.CONTEXT);

        assertTrue(out.contains("+added"), "改动行必须保留");
        assertTrue(out.stream().anyMatch(l -> l.contains("行未改")), "远端上下文应折叠: " + out);
        assertTrue(out.size() < lines.size(), "折叠后应更短");
    }

    // ---------- 端到端:检查点 → diff ----------

    @Test
    void renderListsChangedFilesWithCounts() throws Exception {
        Path file = dir.resolve("a.txt");
        Files.writeString(file, "line1\nline2\nline3\n");
        Checkpoints cp = new Checkpoints(dir);
        cp.record("Edit", List.of(file));          // 基线 = line2 那一版

        Files.writeString(file, "line1\nCHANGED\nline3\nline4\n");

        String listing = ChangeDiff.render(dir, cp);

        assertTrue(listing.contains("a.txt"), listing);
        assertTrue(listing.contains("+2"), "一行替换 + 一行新增 = 2 处新增: " + listing);
        assertTrue(listing.contains("-1"), "一行被删: " + listing);
    }

    @Test
    void renderFileShowsHunkLines() throws Exception {
        Path file = dir.resolve("b.txt");
        Files.writeString(file, "x\ny\nz\n");
        Checkpoints cp = new Checkpoints(dir);
        cp.record("Edit", List.of(file));
        Files.writeString(file, "x\nY\nz\n");

        String detail = ChangeDiff.renderFile(dir, cp, "b.txt");

        assertTrue(detail.contains("-y"), detail);
        assertTrue(detail.contains("+Y"), detail);
        assertTrue(detail.contains("b.txt"), detail);
    }

    @Test
    void absolutePathTargetResolves() throws Exception {
        Path file = dir.resolve("c.txt");
        Files.writeString(file, "1\n");
        Checkpoints cp = new Checkpoints(dir);
        cp.record("Write", List.of(file));
        Files.writeString(file, "1\n2\n");

        String detail = ChangeDiff.renderFile(dir, cp, file.toAbsolutePath().toString());

        assertTrue(detail.contains("+2"), "绝对路径也要能定位到同一个变更: " + detail);
    }

    @Test
    void deletedFileIsReportedNotDiffed() throws Exception {
        Path file = dir.resolve("gone.txt");
        Files.writeString(file, "keep\nme\n");
        Checkpoints cp = new Checkpoints(dir);
        cp.record("Bash", List.of(file));

        Files.delete(file);

        String detail = ChangeDiff.renderFile(dir, cp, "gone.txt");

        assertTrue(detail.contains("已删除或改名"), detail);
        assertFalse(detail.contains("+"), "不存在的文件不该给出增删行: " + detail);
    }

    @Test
    void unchangedContentDropsOutOfTheChangeSet() throws Exception {
        Path file = dir.resolve("same.txt");
        Files.writeString(file, "no change\n");
        Checkpoints cp = new Checkpoints(dir);
        cp.record("Edit", List.of(file));

        String listing = ChangeDiff.render(dir, cp);

        assertTrue(listing.contains("还没有可对照的文件变更"),
                "改回原样/没真正改动的文件不该出现在变更清单: " + listing);
        assertFalse(listing.contains("same.txt"), listing);
    }

    @Test
    void withoutCheckpointsThereIsNothingToCompare() {
        String listing = ChangeDiff.render(dir, new Checkpoints(dir));

        assertTrue(listing.contains("还没有可对照的文件变更"), listing);
        assertEquals("本会话无文件变更", ChangeDiff.summary(dir, new Checkpoints(dir)));
    }

    @Test
    void summaryCompressesToSingleLine() throws Exception {
        Path file = dir.resolve("d.txt");
        Files.writeString(file, "a\n");
        Checkpoints cp = new Checkpoints(dir);
        cp.record("Edit", List.of(file));
        Files.writeString(file, "a\nb\n");

        String summary = ChangeDiff.summary(dir, cp);

        assertFalse(summary.contains("\n"), "TUI notice 是单行通道");
        assertTrue(summary.contains("1 个文件变更"), summary);
    }

    @Test
    void normalizeHandlesRelativeAndAbsoluteTargets() {
        // 期望值取 Path 的平台写法(Windows 用反斜杠),避免把分隔符差异当成缺陷
        String expected = java.nio.file.Path.of("sub", "x.txt").toString();
        assertEquals(expected, ChangeDiff.normalize(dir, "sub/x.txt"));
        assertEquals(expected,
                ChangeDiff.normalize(dir, dir.resolve("sub").resolve("x.txt").toString()));
    }
}
