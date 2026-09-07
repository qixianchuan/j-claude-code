package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Grep/Glob 工具基础行为测试。 */
class SearchToolsTest {

    @TempDir
    Path dir;

    private static JsonNode grepInput(String path, String pattern) {
        var node = JsonNodeFactory.instance.objectNode();
        node.put("path", path);
        node.put("pattern", pattern);
        return node;
    }

    @Test
    void grepFindsMatchesWithLineNumbers() throws Exception {
        Files.writeString(dir.resolve("a.txt"),
                "line one\nTODO fix me\nlast line\n", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("b.txt"), "no match here\n", StandardCharsets.UTF_8);

        GrepTool tool = new GrepTool();
        ToolResult result = tool.invoke(new ToolContext(dir), grepInput(".", "TODO"));
        assertTrue(result.content().contains("a.txt:2: TODO fix me"));
        assertFalse(result.content().contains("b.txt"));
    }

    @Test
    void grepReportsNoMatch() throws Exception {
        Files.writeString(dir.resolve("a.txt"), "nothing\n", StandardCharsets.UTF_8);
        GrepTool tool = new GrepTool();
        ToolResult result = tool.invoke(new ToolContext(dir), grepInput(".", "ZZZ_NOPE"));
        assertTrue(result.content().contains("无匹配"));
    }

    @Test
    void globFindsFilesByPattern() throws Exception {
        Files.createDirectories(dir.resolve("src/main"));
        Files.writeString(dir.resolve("src/main/A.java"), "x", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("src/main/B.java"), "x", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("README.md"), "x", StandardCharsets.UTF_8);

        GlobTool tool = new GlobTool();
        var node = JsonNodeFactory.instance.objectNode();
        node.put("pattern", "**/*.java");
        ToolResult result = tool.invoke(new ToolContext(dir), node);
        assertTrue(result.content().contains("src/main/A.java"));
        assertTrue(result.content().contains("src/main/B.java"));
        assertFalse(result.content().contains("README"));
    }

    /** 非法正则:转成 ToolException 让模型自行纠正,而不是 PatternSyntaxException 穿透回合。 */
    @Test
    void grepInvalidRegexReturnsToolError() {
        GrepTool tool = new GrepTool();
        ToolException e = assertThrows(ToolException.class,
                () -> tool.invoke(new ToolContext(dir), grepInput(".", "foo(")));
        assertTrue(e.getMessage().contains("正则"), "错误信息应说明是正则问题");
    }

    /** 非法 glob:同 GrepTool,转成可读的 ToolException。 */
    @Test
    void globInvalidPatternReturnsToolError() {
        GlobTool tool = new GlobTool();
        var node = JsonNodeFactory.instance.objectNode();
        node.put("pattern", "[a-");
        ToolException e = assertThrows(ToolException.class,
                () -> tool.invoke(new ToolContext(dir), node));
        assertTrue(e.getMessage().contains("glob"), "错误信息应说明是 glob 问题");
    }
}
