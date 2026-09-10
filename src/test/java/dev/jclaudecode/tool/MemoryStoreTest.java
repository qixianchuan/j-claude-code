package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 长期记忆(notes/326,学自 soloncode-ref MemoryProvider 双作用域 Markdown 模型)。 */
class MemoryStoreTest {

    @TempDir
    Path dir;

    // ---- MemoryStore 存储层 ----

    @Test
    void appendAndRoundTrip() throws Exception {
        Path file = dir.resolve(".jclaudecode").resolve("MEMORY.md");
        assertNull(MemoryStore.read(file), "文件不存在时 read 返回 null");

        MemoryStore.append(file, "用户偏好中文回复");
        MemoryStore.append(file, "构建命令是 mvn test");

        String content = MemoryStore.read(file);
        assertTrue(content.contains("用户偏好中文回复"));
        assertTrue(content.contains("构建命令是 mvn test"));
        assertTrue(content.contains("\n"), "两条记忆分两行");
    }

    @Test
    void memorySectionEmptyWhenNoMemory() {
        assertNull(MemoryStore.memorySection(dir), "无记忆文件时不注入");
    }

    @Test
    void memorySectionContainsBothScopes() throws Exception {
        Path projectFile = dir.resolve(".jclaudecode").resolve("MEMORY.md");
        Files.createDirectories(projectFile.getParent());
        Files.writeString(projectFile, "项目事实A");
        // global 域经 Skills.homeDir(),受 JCC_HOME 环境变量控制——这里只验 project 段
        String section = MemoryStore.memorySection(dir);
        assertTrue(section.contains("长期记忆"));
        assertTrue(section.contains("项目事实A"));
        assertTrue(section.contains("memory 工具"), "注入段必须告诉模型可用 memory 工具");
    }

    @Test
    void memorySectionTruncatesOversized() throws Exception {
        Path projectFile = dir.resolve(".jclaudecode").resolve("MEMORY.md");
        Files.createDirectories(projectFile.getParent());
        Files.writeString(projectFile, "x".repeat(MemoryStore.INJECT_MAX_BYTES + 500));
        String section = MemoryStore.memorySection(dir);
        assertTrue(section.contains("已截断"), "超限注入必须提示截断");
        assertTrue(section.length() < MemoryStore.INJECT_MAX_BYTES + 300);
    }

    // ---- MemoryTool 工具层 ----

    private ToolContext ctx() {
        return new ToolContext(dir);
    }

    private ObjectNode input(String action, String scope, String entry) {
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        if (action != null) node.put("action", action);
        if (scope != null) node.put("scope", scope);
        if (entry != null) node.put("entry", entry);
        return node;
    }

    @Test
    void toolAppendThenReadProjectScope() throws Exception {
        MemoryTool tool = new MemoryTool();
        ToolResult appended = tool.invoke(ctx(), input("append", "project", "该仓库用 JDK21"));
        assertTrue(appended.content().contains("已记入"));
        // 落盘位置:项目域
        assertTrue(Files.readString(dir.resolve(".jclaudecode").resolve("MEMORY.md")).contains("该仓库用 JDK21"));

        ToolResult readBack = tool.invoke(ctx(), input("read", "project", null));
        assertTrue(readBack.content().contains("该仓库用 JDK21"));
    }

    @Test
    void toolDefaultsAreReadAndProject() throws Exception {
        MemoryTool tool = new MemoryTool();
        ToolResult result = tool.invoke(ctx(), input(null, null, null));
        assertTrue(result.content().contains("记忆为空"), "默认 action=read scope=project");
    }

    @Test
    void toolValidationErrors() {
        MemoryTool tool = new MemoryTool();
        // 非法 scope
        ToolException e1 = assertThrows(ToolException.class,
                () -> tool.invoke(ctx(), input("read", "bogus", null)));
        assertTrue(e1.getMessage().contains("scope"));
        // 非法 action
        ToolException e2 = assertThrows(ToolException.class,
                () -> tool.invoke(ctx(), input("delete", null, null)));
        assertTrue(e2.getMessage().contains("action"));
        // append 缺 entry
        ToolException e3 = assertThrows(ToolException.class,
                () -> tool.invoke(ctx(), input("append", "project", null)));
        assertTrue(e3.getMessage().contains("entry"));
        ToolException e4 = assertThrows(ToolException.class,
                () -> tool.invoke(ctx(), input("append", "project", "   ")));
        assertTrue(e4.getMessage().contains("entry"));
    }

    @Test
    void toolAppendTruncatesOversizedEntry() throws Exception {
        MemoryTool tool = new MemoryTool();
        ToolResult result = tool.invoke(ctx(), input("append", "project", "y".repeat(600)));
        assertTrue(result.content().contains("已记入"));
        String content = Files.readString(dir.resolve(".jclaudecode").resolve("MEMORY.md"));
        assertEquals(500, content.strip().length(), "单条记忆上限 500 字符");
    }

    @Test
    void specIsNotReadOnlyAndDescribesUse() {
        ToolSpec spec = new MemoryTool().spec();
        assertEquals("memory", spec.name());
        assertTrue(!spec.readOnly(), "append 写文件,必须交权限门裁决");
        assertTrue(spec.description().contains("append"));
    }
}
