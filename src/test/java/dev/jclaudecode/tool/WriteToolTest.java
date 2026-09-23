package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Write 工具测试:越界拒绝、父目录自动创建、覆盖语义、空内容(ADR-003)。 */
class WriteToolTest {

    @TempDir
    Path dir;

    private static JsonNode input(String file, String content) {
        var node = JsonNodeFactory.instance.objectNode();
        node.put("file_path", file);
        node.put("content", content);
        return node;
    }

    @Test
    void writeOutsideCwdIsRejected() throws Exception {
        Path outside = dir.getParent().resolve("outside-write-" + System.nanoTime() + ".txt");
        WriteTool tool = new WriteTool();
        ToolContext ctx = new ToolContext(dir, new FileStateCache());
        try {
            assertThrows(ToolException.class,
                    () -> tool.invoke(ctx, input(outside.toString(), "nope")));
            assertFalse(Files.exists(outside), "越界写入被拒时不应创建文件");
        } finally {
            Files.deleteIfExists(outside);
        }
    }

    /** 父目录不存在时自动创建(官方 Write 语义)。 */
    @Test
    void writeCreatesMissingParentDirectories() throws Exception {
        WriteTool tool = new WriteTool();
        ToolContext ctx = new ToolContext(dir, new FileStateCache());

        ToolResult result = tool.invoke(ctx, input("a/b/c.txt", "nested"));
        assertTrue(result.content().contains("已新建"));
        Path created = dir.resolve("a/b/c.txt");
        assertTrue(Files.isRegularFile(created), "应自动创建缺失的父目录");
        assertEquals("nested", Files.readString(created, StandardCharsets.UTF_8));
    }

    /** 覆盖既有文件:报告"已覆盖",并刷新 FileStateCache 供后续 Edit 直接使用。 */
    @Test
    void overwriteReportsOverwriteAndRefreshesCache() throws Exception {
        Path file = dir.resolve("f.txt");
        Files.writeString(file, "old", StandardCharsets.UTF_8);
        FileStateCache cache = new FileStateCache();
        WriteTool tool = new WriteTool();
        ToolContext ctx = new ToolContext(dir, cache);

        ToolResult result = tool.invoke(ctx, input("f.txt", "new content"));
        assertTrue(result.content().contains("已覆盖"));
        assertEquals("new content", Files.readString(file, StandardCharsets.UTF_8));

        FileStateCache.FileState state = cache.get(file);
        assertNotNull(state, "写入后应登记文件状态");
        FileTime mtime = Files.getLastModifiedTime(file);
        assertTrue(cache.isFresh(file, mtime.toMillis()), "缓存应记录写后的真实 mtime");
        assertEquals(Files.size(file), state.size());
    }

    /** 空内容合法(清空文件 / 建空占位文件)。 */
    @Test
    void writeEmptyContent() throws Exception {
        WriteTool tool = new WriteTool();
        ToolContext ctx = new ToolContext(dir, new FileStateCache());

        ToolResult result = tool.invoke(ctx, input("empty.txt", ""));
        assertTrue(result.content().contains("已新建"));
        assertTrue(result.content().contains("0 字符"));
        Path created = dir.resolve("empty.txt");
        assertTrue(Files.isRegularFile(created));
        assertEquals(0L, Files.size(created));
    }

    /** 原子落盘后不得残留 .tmp 临时文件(审查 P0)。 */
    @Test
    void atomicWriteLeavesNoTempFile() throws Exception {
        WriteTool tool = new WriteTool();
        ToolContext ctx = new ToolContext(dir, new FileStateCache());

        tool.invoke(ctx, input("f.txt", "hello"));

        assertFalse(Files.exists(dir.resolve("f.txt.tmp")), "Write 原子落盘后不应残留 .tmp");
        assertEquals("hello", Files.readString(dir.resolve("f.txt"), StandardCharsets.UTF_8));
    }
}
