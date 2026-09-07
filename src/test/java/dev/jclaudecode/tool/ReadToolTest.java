package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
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

    private static JsonNode input(String file) {
        return JsonNodeFactory.instance.objectNode().put("file_path", file);
    }

    private static ObjectNode input(String file, long offset) {
        return JsonNodeFactory.instance.objectNode().put("file_path", file).put("offset", offset);
    }

    /**
     * 只给 offset、不给 limit:应从该行读到文件末尾。
     * 修复前 {@code offset + Long.MAX_VALUE - 1} 溢出成负数 → 静默返回空内容(审查 round 28)。
     */
    @Test
    void readFromOffsetWithoutLimitReturnsTailOfFile() throws Exception {
        Files.writeString(dir.resolve("a.txt"),
                "line1\nline2\nline3\nline4\nline5\n", StandardCharsets.UTF_8);
        ReadTool tool = new ReadTool();
        ToolContext ctx = new ToolContext(dir);

        ToolResult result = tool.invoke(ctx, input("a.txt", 3));
        assertTrue(result.content().contains("line3"), "应包含起始行");
        assertTrue(result.content().contains("line5"), "应一直读到文件末尾");
        assertFalse(result.content().contains("line2"), "起始行之前的内容不应出现");
        assertFalse(result.content().contains("…(剩余"), "读到末尾时不应提示还有剩余行");
    }

    /** 二进制/非 UTF-8 文件 → 可读的 ToolException,而不是底层 "Input length = 1"。 */
    @Test
    void readBinaryFileReportsFriendlyError() throws Exception {
        Files.write(dir.resolve("bin.dat"), new byte[]{(byte) 0xFF, (byte) 0xFE, 0x00, 0x41});
        ReadTool tool = new ReadTool();
        ToolContext ctx = new ToolContext(dir);

        ToolException ex = assertThrows(ToolException.class, () -> tool.invoke(ctx, input("bin.dat")));
        assertTrue(ex.getMessage().contains("UTF-8"), "错误信息应提示 UTF-8,便于模型自查");
    }

    @Test
    void readMissingFileThrowsToolException() {
        ReadTool tool = new ReadTool();
        ToolContext ctx = new ToolContext(dir);

        ToolException ex = assertThrows(ToolException.class,
                () -> tool.invoke(ctx, input("no-such-file.txt")));
        assertTrue(ex.getMessage().contains("不存在"));
    }

    /** offset 超出文件行数:给出明确提示,而不是返回空内容让模型误判文件为空。 */
    @Test
    void readOffsetBeyondFileEndIsReported() throws Exception {
        Files.writeString(dir.resolve("a.txt"), "only-one\n", StandardCharsets.UTF_8);
        ReadTool tool = new ReadTool();
        ToolContext ctx = new ToolContext(dir);

        ToolResult result = tool.invoke(ctx, input("a.txt", 100));
        assertTrue(result.content().contains("起始行超出文件行数"));
    }
}