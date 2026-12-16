package dev.jclaudecode.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 项目约定文件加载(notes/366,阶段十 G55):
 * 全局/项目根启动段、子目录按需段(去重)、单文件截断、cwd 外文件不触发。
 */
class ProjectContextTest {

    @TempDir
    Path dir;

    @TempDir
    Path globalDir;

    @Test
    void bootSectionCombinesGlobalAndProject() throws Exception {
        Files.writeString(globalDir.resolve("JCC.md"), "全局: 用 pnpm 不用 npm");
        Files.writeString(dir.resolve("JCC.md"), "项目: 全部代码走 dev.jclaudecode 包");

        String section = ProjectContext.bootSection(dir, globalDir);

        assertNotNull(section);
        assertTrue(section.contains("全局: 用 pnpm 不用 npm"));
        assertTrue(section.contains("项目: 全部代码走 dev.jclaudecode 包"));
        assertTrue(section.contains("项目约定(JCC.md)"), "段头要有标识");
    }

    @Test
    void bootSectionReturnsNullWhenNothingExists() {
        assertNull(ProjectContext.bootSection(dir, globalDir), "两层都没有就不注入");
    }

    @Test
    void bootSectionWorksWithOnlyGlobal() throws Exception {
        Files.writeString(globalDir.resolve("JCC.md"), "仅全局约定");
        String section = ProjectContext.bootSection(dir, globalDir);
        assertNotNull(section);
        assertTrue(section.contains("仅全局约定"));
    }

    @Test
    void subdirectorySectionFindsNearestChainAndDeduplicates() throws Exception {
        Path sub = dir.resolve("src").resolve("main");
        Files.createDirectories(sub);
        Files.writeString(sub.resolve("JCC.md"), "本目录: 一律 final");
        Path file = sub.resolve("App.java");
        Files.writeString(file, "class App {}");

        Set<Path> seen = new HashSet<>();
        String first = ProjectContext.subdirectorySection(dir, file, seen);
        assertNotNull(first, "首次触达应发现子目录约定");
        assertTrue(first.contains("本目录: 一律 final"));

        String second = ProjectContext.subdirectorySection(dir, file, seen);
        assertNull(second, "同一约定会话内只注入一次");
    }

    @Test
    void subdirectorySectionIgnoresOutsideCwdAndCwdItself() throws Exception {
        Set<Path> seen = new HashSet<>();
        // cwd 根的 JCC.md 属于 bootSection 职责,按需段不重复管
        Files.writeString(dir.resolve("JCC.md"), "项目根约定");
        assertNull(ProjectContext.subdirectorySection(dir, dir.resolve("a.txt"), seen));

        // cwd 之外的文件不触发
        Path outside = dir.resolve("..").resolve("outside-" + System.nanoTime() + ".txt");
        try {
            Files.writeString(outside, "x");
            assertNull(ProjectContext.subdirectorySection(dir, outside, seen));
        } finally {
            Files.deleteIfExists(outside);
        }
    }

    @Test
    void oversizedConventionIsTruncatedWithMarker() throws Exception {
        Path sub = dir.resolve("big");
        Files.createDirectories(sub);
        String big = "x".repeat(ProjectContext.MAX_FILE_CHARS + 500);
        Files.writeString(sub.resolve("JCC.md"), big);

        Set<Path> seen = new HashSet<>();
        String section = ProjectContext.subdirectorySection(dir, sub.resolve("a.txt"), seen);

        assertNotNull(section);
        assertFalse(section.contains("x".repeat(ProjectContext.MAX_FILE_CHARS + 100)),
                "超限内容必须被截断");
        assertTrue(section.contains("约定过长已截断"), "截断要有标注,并指路 Read 全文");
        assertTrue(section.contains("用 Read 工具按需读取"));
    }

    @Test
    void corruptedConventionFileDoesNotBreakSection() throws Exception {
        Path sub = dir.resolve("bad");
        Files.createDirectories(sub);
        Path convention = sub.resolve("JCC.md");
        Files.write(convention, new byte[]{(byte) 0xFF, (byte) 0xFE}); // 非法 UTF-8

        Set<Path> seen = new HashSet<>();
        String section = ProjectContext.subdirectorySection(dir, sub.resolve("a.txt"), seen);
        assertNotNull(section, "约定读不出来也不能让注入流程崩掉");
        assertTrue(section.contains("约定文件读取失败"));
    }

    @Test
    void invalidUtf8BeyondPreviewDoesNotBreakConventionSection() throws Exception {
        // 第 21 批:旧实现 Files.readString 整读 JCC.md,前缀远处的坏字节会让整个约定被跳过;
        // 有界前缀只读 MAX_FILE_CHARS+1 字符,应照常注入前缀并标截断。
        Path sub = dir.resolve("bad-tail");
        Files.createDirectories(sub);
        byte[] prefix = "z".repeat(20_000).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] bytes = new byte[prefix.length + 4];
        System.arraycopy(prefix, 0, bytes, 0, prefix.length);
        bytes[prefix.length] = (byte) 0xFF;
        Files.write(sub.resolve("JCC.md"), bytes);

        Set<Path> seen = new HashSet<>();
        String section = ProjectContext.subdirectorySection(dir, sub.resolve("a.txt"), seen);

        assertNotNull(section);
        assertFalse(section.contains("约定文件读取失败"), "前缀远处的坏字节不应阻断约定注入: " + section);
        assertTrue(section.contains("z".repeat(ProjectContext.MAX_FILE_CHARS)), "应保留前缀正文");
        assertTrue(section.contains("约定过长已截断"), "应标注截断");
    }
}
