package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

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
}