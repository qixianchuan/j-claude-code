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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Glob 工具冒烟测试:命中匹配、无匹配提示、非法模式转换(审查 P0 后补覆盖)。 */
class GlobToolTest {

    @TempDir
    Path dir;

    private static JsonNode input(String path, String pattern) {
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        if (path != null) {
            node.put("path", path);
        }
        node.put("pattern", pattern);
        return node;
    }

    @Test
    void globFindsMatchingFiles() throws Exception {
        Files.writeString(dir.resolve("A.java"), "a", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("B.txt"), "b", StandardCharsets.UTF_8);

        GlobTool tool = new GlobTool();
        ToolContext ctx = new ToolContext(dir, new FileStateCache());
        ToolResult result = tool.invoke(ctx, input(".", "*.java"));
        assertTrue(result.content().contains("A.java"), result.content());
        assertTrue(result.content().contains("共 1 个"), result.content());
    }

    @Test
    void globReportsNoMatch() throws Exception {
        GlobTool tool = new GlobTool();
        ToolContext ctx = new ToolContext(dir, new FileStateCache());
        ToolResult result = tool.invoke(ctx, input(".", "*.java"));
        assertTrue(result.content().contains("无匹配"), result.content());
    }

    /** 非法 glob 是模型高频失误,必须转成可读的 ToolException,而不是让未检查异常穿透。 */
    @Test
    void invalidPatternIsToolException() {
        GlobTool tool = new GlobTool();
        ToolContext ctx = new ToolContext(dir, new FileStateCache());
        assertThrows(ToolException.class, () -> tool.invoke(ctx, input(".", "[unclosed")));
    }

    // ---------- 第 36 批：GlobTool 契约与边界补测 ----------

    @Test
    void blankPatternAndMissingDirectoryRejected() {
        GlobTool tool = new GlobTool();
        ToolContext ctx = new ToolContext(dir, new FileStateCache());
        ToolException blank = assertThrows(ToolException.class,
                () -> tool.invoke(ctx, input(".", "   ")));
        assertTrue(blank.getMessage().contains("pattern 不能为空"), blank.getMessage());
        ToolException missing = assertThrows(ToolException.class,
                () -> tool.invoke(ctx, input("no-such-dir", "*.java")));
        assertTrue(missing.getMessage().contains("目录不存在"), missing.getMessage());
    }

    @Test
    void directoriesAndSymlinksAreNotReturnedAsFiles() throws Exception {
        Path real = dir.resolve("real.java");
        Files.writeString(real, "class Real {}", StandardCharsets.UTF_8);
        Files.createDirectory(dir.resolve("folder.java"));
        boolean symlinkCreated = false;
        try {
            Files.createSymbolicLink(dir.resolve("link.java"), real.getFileName());
            symlinkCreated = true;
        } catch (UnsupportedOperationException | java.io.IOException e) {
            // Windows 未开开发者/管理员权限时无法创建符号链接：仍验证目录过滤，链接断言按环境跳过
        }

        GlobTool tool = new GlobTool();
        ToolContext ctx = new ToolContext(dir, new FileStateCache());
        ToolResult result = tool.invoke(ctx, input(".", "*.java"));

        assertTrue(result.content().contains("real.java"), result.content());
        assertFalse(result.content().contains("folder.java"), "目录不应匹配为文件: " + result.content());
        if (symlinkCreated) {
            assertFalse(result.content().contains("link.java"), "符号链接不应被当普通文件: " + result.content());
        }
        assertEquals("real.java\n(共 1 个)", result.content(), "精确总数且无截断后缀");
    }

    @Test
    void truncatesAtMaxResultsAndReportsTotal() throws Exception {
        for (int i = 0; i < 201; i++) {
            Files.writeString(dir.resolve(String.format("f%03d.txt", i)), "x", StandardCharsets.UTF_8);
        }
        GlobTool tool = new GlobTool();
        ToolContext ctx = new ToolContext(dir, new FileStateCache());
        ToolResult result = tool.invoke(ctx, input(".", "*.txt"));

        String content = result.content();
        assertTrue(content.endsWith("…(共 201 个,仅显示前 200 个)"), content);
        long listed = content.lines().filter(l -> l.startsWith("f")).count();
        assertEquals(200, listed, "只应列出前 200 个文件");
        assertTrue(content.contains("f000.txt") && content.contains("f199.txt"), content);
        assertFalse(content.contains("f200.txt"), "第 201 个不应出现: " + content);
    }

    @Test
    void nestedPatternUsesForwardSlashAndFilenameSort() throws Exception {
        Path sub = dir.resolve("sub");
        Files.createDirectory(sub);
        Files.writeString(sub.resolve("z.java"), "z", StandardCharsets.UTF_8);
        Files.writeString(sub.resolve("a.java"), "a", StandardCharsets.UTF_8);
        GlobTool tool = new GlobTool();
        ToolContext ctx = new ToolContext(dir, new FileStateCache());
        ToolResult result = tool.invoke(ctx, input(".", "**/*.java"));
        assertEquals("sub/a.java\nsub/z.java\n(共 2 个)", result.content(),
                "相对路径统一 '/' 且按文件名排序");
    }
}