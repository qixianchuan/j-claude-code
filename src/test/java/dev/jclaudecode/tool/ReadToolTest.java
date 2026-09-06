package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** ReadTool 越界动态询问测试(notes/13 D5 / FR-20 v0.2)。 */
class ReadToolTest {

    @TempDir
    Path dir;

    @Test
    void outsideCwdDeniedWithoutAsker() throws Exception {
        Path outside = dir.getParent().resolve("outside-deny-" + System.nanoTime() + ".txt");
        try {
            Files.writeString(outside, "secret");
            ReadTool tool = new ReadTool();
            ToolContext ctx = new ToolContext(dir); // askPermission == null → 拒绝
            var input = JsonNodeFactory.instance.objectNode().put("file_path", outside.toString());

            ToolException ex = assertThrows(ToolException.class, () -> tool.invoke(ctx, input));
            assertTrue(ex.getMessage().contains("工作目录之外"));
        } finally {
            Files.deleteIfExists(outside);
        }
    }

    @Test
    void outsideCwdAllowedWhenAskerConsents() throws Exception {
        Path outside = dir.getParent().resolve("outside-ok-" + System.nanoTime() + ".txt");
        try {
            Files.writeString(outside, "hello-outside");
            ReadTool tool = new ReadTool();
            ToolContext ctx = new ToolContext(dir, new FileStateCache(), (toolName, input, reason) -> true);
            var input = JsonNodeFactory.instance.objectNode().put("file_path", outside.toString());

            ToolResult result = tool.invoke(ctx, input);
            assertTrue(result.content().contains("hello-outside"), "aske 同意后应放行越界读取");
        } finally {
            Files.deleteIfExists(outside);
        }
    }

    @Test
    void insideCwdReadsWithoutAnyAsker() throws Exception {
        Path file = dir.resolve("a.txt");
        Files.writeString(file, "content-inside");
        ReadTool tool = new ReadTool();
        ToolContext ctx = new ToolContext(dir);
        var input = JsonNodeFactory.instance.objectNode().put("file_path", "a.txt");

        ToolResult result = tool.invoke(ctx, input);
        assertTrue(result.content().contains("content-inside"));
    }
}