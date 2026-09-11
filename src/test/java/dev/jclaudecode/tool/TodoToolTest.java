package dev.jclaudecode.tool;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Todo 工具与存储(notes/372,阶段十 G58):
 * 三态状态机、持久化 roundtrip、超限截断、损坏文件按空清单、工具动作全分支。
 */
class TodoToolTest {

    @TempDir
    Path dir;

    @Test
    void storeRoundTripsAcrossInstances() throws Exception {
        TodoStore first = new TodoStore(dir);
        int id = first.add("实现 hooks");
        first.update(id, TodoStore.Status.IN_PROGRESS, null);

        TodoStore second = new TodoStore(dir); // 新实例读同一文件
        List<TodoStore.Todo> todos = second.list();
        assertEquals(1, todos.size());
        assertEquals("实现 hooks", todos.get(0).text());
        assertEquals(TodoStore.Status.IN_PROGRESS, todos.get(0).status());
    }

    @Test
    void threeStateTransitions() throws Exception {
        TodoStore store = new TodoStore(dir);
        int id = store.add("任务");
        store.update(id, TodoStore.Status.IN_PROGRESS, null);
        store.update(id, TodoStore.Status.COMPLETED, null);
        assertEquals(TodoStore.Status.COMPLETED, store.list().get(0).status());
        assertTrue(store.render().contains("[x]"));
        assertTrue(store.render().contains("已完成 1"));
    }

    @Test
    void removeAndUnknownId() throws Exception {
        TodoStore store = new TodoStore(dir);
        int id = store.add("临时任务");
        assertTrue(store.remove(id));
        assertFalse(store.remove(id), "重复删除应返回 false 而不是抛错");
        assertFalse(store.update(999, TodoStore.Status.PENDING, null));
    }

    @Test
    void oversizedTextIsClipped() throws Exception {
        TodoStore store = new TodoStore(dir);
        int id = store.add("x".repeat(TodoStore.MAX_TEXT_CHARS + 100));
        String text = store.list().get(0).text();
        assertTrue(text.length() <= TodoStore.MAX_TEXT_CHARS + 1, "超限必须截断");
        assertTrue(text.endsWith("…"));
        assertEquals(id, store.list().get(0).id());
    }

    @Test
    void corruptFileFallsBackToEmpty() throws Exception {
        Path file = dir.resolve(".jclaudecode").resolve("todos.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{not json");
        TodoStore store = new TodoStore(dir);
        assertEquals(0, store.list().size(), "坏文件按空清单继续,不抛错");
        // 且下次写入能恢复
        assertTrue(store.add("重建后") > 0);
        assertEquals(1, store.list().size());
    }

    @Test
    void toolAddUpdateListRemoveFlow() throws Exception {
        TodoTool tool = new TodoTool(new TodoStore(dir));
        var ctx = new ToolContext(dir);
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();

        var add = tool.invoke(ctx, mapper.readTree("{\"action\":\"add\",\"text\":\"拆步骤 A\"}"));
        assertTrue(add.content().contains("#1"));

        tool.invoke(ctx, mapper.readTree("{\"action\":\"update\",\"id\":1,\"status\":\"completed\"}"));
        var list = tool.invoke(ctx, mapper.readTree("{\"action\":\"list\"}"));
        assertTrue(list.content().contains("[x] 拆步骤 A"));

        var remove = tool.invoke(ctx, mapper.readTree("{\"action\":\"remove\",\"id\":1}"));
        assertTrue(remove.content().contains("已删除"));
    }

    @Test
    void toolRejectsBadInput() throws Exception {
        TodoTool tool = new TodoTool(new TodoStore(dir));
        var ctx = new ToolContext(dir);
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();

        assertThrows(ToolException.class,
                () -> tool.invoke(ctx, mapper.readTree("{\"action\":\"add\"}")), "add 缺 text");
        assertThrows(ToolException.class,
                () -> tool.invoke(ctx, mapper.readTree("{\"action\":\"frobnicate\"}")), "未知 action");
        assertThrows(ToolException.class,
                () -> tool.invoke(ctx, mapper.readTree(
                        "{\"action\":\"update\",\"id\":7,\"status\":\"done\"}")), "非法状态值");
        assertThrows(ToolException.class,
                () -> tool.invoke(ctx, mapper.readTree(
                        "{\"action\":\"update\",\"id\":7,\"status\":\"pending\"}")), "不存在的 id");
    }
}
