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

/** Grep 工具冒烟测试:命中匹配(file:line)、无匹配提示、非法正则转换(审查 P0 后补覆盖)。 */
class GrepToolTest {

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
    void grepFindsMatchWithFileLine() throws Exception {
        Files.writeString(dir.resolve("f.txt"),
                "line one" + "\n" + "TODO here" + "\n" + "line three" + "\n",
                StandardCharsets.UTF_8);

        GrepTool tool = new GrepTool();
        ToolContext ctx = new ToolContext(dir, new FileStateCache());
        ToolResult result = tool.invoke(ctx, input(".", "TODO"));
        assertTrue(result.content().contains("f.txt:2"), result.content());
    }

    @Test
    void grepReportsNoMatch() throws Exception {
        Files.writeString(dir.resolve("f.txt"), "clean content", StandardCharsets.UTF_8);

        GrepTool tool = new GrepTool();
        ToolContext ctx = new ToolContext(dir, new FileStateCache());
        ToolResult result = tool.invoke(ctx, input(".", "zzz"));
        assertTrue(result.content().contains("无匹配"), result.content());
    }

    /** 非法正则必须转成可读的 ToolException(审查 round 28 口径),不能穿透炸掉回合。 */
    @Test
    void invalidRegexIsToolException() throws Exception {
        Files.writeString(dir.resolve("f.txt"), "x", StandardCharsets.UTF_8);

        GrepTool tool = new GrepTool();
        ToolContext ctx = new ToolContext(dir, new FileStateCache());
        assertThrows(ToolException.class, () -> tool.invoke(ctx, input(".", "[unclosed")));
    }
}