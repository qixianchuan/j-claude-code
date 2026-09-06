package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Edit 工具契约测试:read-before-write、mtime 过期、唯一性、replace_all(ADR-003)。 */
class EditToolTest {

    @TempDir
    Path dir;

    private Path write(String name, String content) throws Exception {
        Path file = dir.resolve(name);
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return file;
    }

    private static JsonNode input(String file, String oldString, String newString, Boolean replaceAll) {
        var node = JsonNodeFactory.instance.objectNode();
        node.put("file_path", file);
        node.put("old_string", oldString);
        node.put("new_string", newString);
        if (replaceAll != null) {
            node.put("replace_all", replaceAll);
        }
        return node;
    }

    private static FileStateCache readCache(Path file) throws Exception {
        FileStateCache cache = new FileStateCache();
        cache.markRead(file, Files.getLastModifiedTime(file).toMillis(), Files.size(file));
        return cache;
    }

    @Test
    void editUniqueReplacementSucceeds() throws Exception {
        Path file = write("f.txt", "hello world");
        EditTool tool = new EditTool();
        ToolContext ctx = new ToolContext(dir, readCache(file));

        ToolResult result = tool.invoke(ctx, input("f.txt", "hello", "bye", null));
        assertTrue(result.content().contains("已替换 1 处"));
        assertEquals("bye world", Files.readString(file, StandardCharsets.UTF_8));
    }

    @Test
    void editWithoutReadIsRejected() throws Exception {
        write("f.txt", "hello world");
        EditTool tool = new EditTool();
        // 故意不 markRead
        ToolContext ctx = new ToolContext(dir, new FileStateCache());
        ToolException e = assertThrows(ToolException.class,
                () -> tool.invoke(ctx, input("f.txt", "hello", "bye", null)));
        assertTrue(e.getMessage().contains("请先用 Read"));
    }

    @Test
    void editStaleMtimeIsRejected() throws Exception {
        Path file = write("f.txt", "hello world");
        FileStateCache cache = new FileStateCache();
        cache.markRead(file, Files.getLastModifiedTime(file).toMillis() - 5000, Files.size(file));
        EditTool tool = new EditTool();
        ToolContext ctx = new ToolContext(dir, cache);

        ToolException e = assertThrows(ToolException.class,
                () -> tool.invoke(ctx, input("f.txt", "hello", "bye", null)));
        assertTrue(e.getMessage().contains("被外部修改"));
    }

    @Test
    void editNonUniqueIsRejected() throws Exception {
        write("f.txt", "aaa aaa bbb");
        EditTool tool = new EditTool();
        ToolContext ctx = new ToolContext(dir, readCache(dir.resolve("f.txt")));
        ToolException e = assertThrows(ToolException.class,
                () -> tool.invoke(ctx, input("f.txt", "aaa", "x", null)));
        assertTrue(e.getMessage().contains("不唯一"));
    }

    @Test
    void editReplaceAllReplacesAll() throws Exception {
        Path file = write("f.txt", "aaa aaa bbb");
        EditTool tool = new EditTool();
        ToolContext ctx = new ToolContext(dir, readCache(file));
        ToolResult result = tool.invoke(ctx, input("f.txt", "aaa", "x", true));
        assertTrue(result.content().contains("已替换 2 处"));
        assertEquals("x x bbb", Files.readString(file, StandardCharsets.UTF_8));
    }
}
