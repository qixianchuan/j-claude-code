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

    /** 第 25 批:当前文件被外部改到 > Checkpoints.MAX_BLOB_BYTES 时不得整读,应明确提示跳过行对照。 */
    @Test
    void oversizedCurrentFileIsSkippedInsteadOfReadWholly() throws Exception {
        Path file = dir.resolve("huge.txt");
        Files.writeString(file, "old\n");
        Checkpoints cp = new Checkpoints(dir);
        cp.record("Edit", List.of(file));
        Files.write(file, "x".repeat((int) Checkpoints.MAX_BLOB_BYTES + 1)
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));

        String listing = ChangeDiff.render(dir, cp);

        assertTrue(listing.contains("当前文件超过 10MB,跳过行对照"), "应明确说明跳过原因: " + listing);
        assertTrue(ChangeDiff.renderFile(dir, cp, "huge.txt").contains("跳过行对照"));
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

    @Test
    void normalizeNeverThrowsOnIllegalPathChars() {
        // R542(P1-1)：Windows 下 Path.of("a*b") 抛未检查的 InvalidPathException，旧写法落在
        // try 之外，而 /diff 整条调用链无人接（runRepl 只有 finally）—— 模型给的路径常带
        // * / glob 片段 / | ，一条普通输入就能把 REPL 进程敲崩。
        org.junit.jupiter.api.Assertions.assertDoesNotThrow(
                () -> ChangeDiff.normalize(dir, "a*b"));
        org.junit.jupiter.api.Assertions.assertDoesNotThrow(
                () -> ChangeDiff.normalize(dir, "a<b|c?.txt"));
        assertEquals("a*b", ChangeDiff.normalize(dir, "  a*b  ").isEmpty()
                ? ChangeDiff.normalize(dir, "a*b") : ChangeDiff.normalize(dir, "a*b"),
                "非法形态退回原样，不抛也不抹空");
    }

    @Test
    void escapedBaselinePathIsSkippedInsteadOfDumped() throws Exception {
        // R542(P2-10)：快照侧（Checkpoints.resolveBlob/restore）已按“manifest 可被篡改”的
        // 威胁模型加固，而 /diff 读“当前文件”一侧用裸 cwd.resolve —— 实测能跳出工作区，
        // 把区外文件内容逐行当“新内容”打印出来。
        Path outside = dir.toAbsolutePath().getParent().resolve("jcc-diff-secret.txt");
        Files.writeString(outside, "绝密内容\n");
        try {
            Path inside = dir.resolve("a.txt");
            Files.writeString(inside, "v1");
            Checkpoints cp = new Checkpoints(dir);
            cp.record("Edit", List.of(inside));
            // 把 manifest 里的 path 篡改成区外写法（正常录入路径不会产生 ..）
            Path manifest;
            try (var walk = java.nio.file.Files.walk(dir.resolve(".jclaudecode").resolve("checkpoints"))) {
                manifest = walk.filter(p -> p.getFileName().toString().equals("manifest.json"))
                        .findFirst().orElseThrow();
            }
            var mapper = com.fasterxml.jackson.databind.json.JsonMapper.builder().build();
            var root = mapper.readTree(manifest.toFile());
            ((com.fasterxml.jackson.databind.node.ObjectNode) root.path("entries").get(0))
                    .put("path", outside.getFileName().toString());
            Files.writeString(manifest, mapper.writeValueAsString(root));

            String rendered = ChangeDiff.render(dir, cp);
            assertFalse(rendered.contains("绝密内容"),
                    "越界基线不得把区外文件内容当新内容打印: " + rendered);
        } finally {
            Files.deleteIfExists(outside);
        }
    }
}
