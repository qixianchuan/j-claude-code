package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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

    /**
     * 编辑成功后不得在目标旁留下临时文件(R523,审查挂账)。
     *
     * <p>原子落盘是"写同目录唯一临时文件 → ATOMIC_MOVE 覆盖目标"。move 成功即消费掉临时文件,
     * 目录里只应剩目标本身。这条断言同时兜住两件事:临时名唯一化没写错成"算了直接写目标",
     * 以及清理路径没被绕过。唯一名之前残留文件无法区分是哪一次调用产生的,唯一化之后
     * 每个残留都能追溯到具体 pid + 时间戳 —— 所以"零残留"这个判据现在才有意义。
     */
    @Test
    void editLeavesNoTempResidue() throws Exception {
        Path file = write("f.txt", "hello world");
        EditTool tool = new EditTool();
        ToolContext ctx = new ToolContext(dir, readCache(file));

        tool.invoke(ctx, input("f.txt", "hello", "bye", null));

        try (var entries = Files.list(dir)) {
            var names = entries.map(p -> p.getFileName().toString())
                    .filter(n -> n.endsWith(".tmp"))
                    .toList();
            assertTrue(names.isEmpty(), "编辑成功后不应残留临时文件,实际残留: " + names);
        }
        assertEquals("bye world", Files.readString(file, StandardCharsets.UTF_8));
    }

    @Test
    void editProducesRestorableCheckpoint() throws Exception {
        // R507(审查 §2.1):Edit 必须在写盘前留下检查点。此前快照在独占锁内用 Files.copy 读
        // 同一文件,Windows 强制锁下必抛 FileSystemException 且被吞成警告 → 每次 Edit 都没有
        // /restore 能力,而测试全绿(没有"Edit 必产检查点"的断言)。本用例把该不变量钉死:
        // 检查点存在、快照可读、且存的正是"修改前"的内容。
        Path file = write("f.txt", "hello world");
        Checkpoints checkpoints = new Checkpoints(dir);
        EditTool tool = new EditTool();
        ToolContext ctx = new ToolContext(dir, readCache(file), null, checkpoints);

        tool.invoke(ctx, input("f.txt", "hello", "bye", null));

        assertEquals("bye world", Files.readString(file, StandardCharsets.UTF_8));
        Checkpoints.Baseline baseline = checkpoints.sessionBaselines().get("f.txt");
        assertNotNull(baseline, "Edit 后应存在检查点,否则 /restore 与 /diff 静默失效");
        assertTrue(baseline.snapshotAvailable(), "检查点快照应可读");
        assertEquals("hello world", Files.readString(baseline.snapshotFile(), StandardCharsets.UTF_8),
                "检查点存的必须是修改前的内容");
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

    /** 多文件批量编辑守护(notes/28 §5,A1):单轮多 Edit = 逐文件调用,共享缓存互不干扰。 */
    @Test
    void sequentialEditsOnDifferentFilesShareCacheCleanly() throws Exception {
        Path a = write("a.txt", "alpha one");
        Path b = write("b.txt", "beta two");
        FileStateCache cache = new FileStateCache();
        cache.markRead(a, Files.getLastModifiedTime(a).toMillis(), Files.size(a));
        cache.markRead(b, Files.getLastModifiedTime(b).toMillis(), Files.size(b));
        EditTool tool = new EditTool();
        ToolContext ctx = new ToolContext(dir, cache);

        // 同一轮内依次改两个文件(AgentLoop 对 turn.toolUses() 的顺序执行路径)
        ToolResult r1 = tool.invoke(ctx, input("a.txt", "alpha", "ALPHA", null));
        ToolResult r2 = tool.invoke(ctx, input("b.txt", "beta", "BETA", null));
        assertTrue(r1.content().contains("已替换 1 处"));
        assertTrue(r2.content().contains("已替换 1 处"));
        assertEquals("ALPHA one", Files.readString(a, StandardCharsets.UTF_8));
        assertEquals("BETA two", Files.readString(b, StandardCharsets.UTF_8));

        // 写后缓存刷新:两文件都可再次 Edit,不报 mtime 过期(每文件独立记录)
        ToolResult r3 = tool.invoke(ctx, input("a.txt", "one", "uno", null));
        assertTrue(r3.content().contains("已替换 1 处"), "a.txt 写后缓存应已刷新,可继续编辑");
        ToolResult r4 = tool.invoke(ctx, input("b.txt", "two", "dos", null));
        assertTrue(r4.content().contains("已替换 1 处"), "b.txt 写后缓存应已刷新,可继续编辑");
        assertEquals("ALPHA uno", Files.readString(a, StandardCharsets.UTF_8));
        assertEquals("BETA dos", Files.readString(b, StandardCharsets.UTF_8));
    }

    /** new_string 里的 {@code $1} 是字面文本,不是分组引用(审查 round 28 修复)。 */
    @Test
    void editReplacementWithDollarSignIsLiteral() throws Exception {
        Path file = write("f.txt", "price: X");
        EditTool tool = new EditTool();
        ToolContext ctx = new ToolContext(dir, readCache(file));

        ToolResult result = tool.invoke(ctx, input("f.txt", "X", "cost: $1", null));
        assertTrue(result.content().contains("已替换 1 处"));
        assertEquals("price: cost: $1", Files.readString(file, StandardCharsets.UTF_8),
                "$ 在 new_string 中应按字面写入,不做分组替换");
    }

    /** new_string 里的反斜杠必须原样保留(Windows 路径高频)。 */
    @Test
    void editReplacementWithBackslashIsLiteral() throws Exception {
        Path file = write("f.txt", "path=OLD");
        EditTool tool = new EditTool();
        ToolContext ctx = new ToolContext(dir, readCache(file));

        tool.invoke(ctx, input("f.txt", "OLD", "C:\\tmp\\x", null));
        assertEquals("path=C:\\tmp\\x", Files.readString(file, StandardCharsets.UTF_8),
                "\\ 在 new_string 中应按字面写入,不被转义吞掉");
    }

    /** 二进制/非 UTF-8 文件 → 可读的 ToolException,而不是 "Input length = 1"。 */
    @Test
    void editBinaryFileReportsFriendlyError() throws Exception {
        Path file = dir.resolve("bin.dat");
        Files.write(file, new byte[]{(byte) 0xFF, (byte) 0xFE, 0x00, 0x41});
        EditTool tool = new EditTool();
        ToolContext ctx = new ToolContext(dir, readCache(file));

        ToolException e = assertThrows(ToolException.class,
                () -> tool.invoke(ctx, input("bin.dat", "A", "B", null)));
        assertTrue(e.getMessage().contains("UTF-8"), "错误信息应提示 UTF-8,便于模型自查");
    }

    @Test
    void editRejectsIdenticalOldAndNew() throws Exception {
        Path file = write("f.txt", "hello world");
        EditTool tool = new EditTool();
        ToolContext ctx = new ToolContext(dir, readCache(file));

        ToolException e = assertThrows(ToolException.class,
                () -> tool.invoke(ctx, input("f.txt", "hello", "hello", null)));
        assertTrue(e.getMessage().contains("不同"));
        assertEquals("hello world", Files.readString(file, StandardCharsets.UTF_8), "被拒绝时不应改动文件");
    }

    @Test
    void editRejectsMissingOldString() throws Exception {
        Path file = write("f.txt", "hello world");
        EditTool tool = new EditTool();
        ToolContext ctx = new ToolContext(dir, readCache(file));

        ToolException e = assertThrows(ToolException.class,
                () -> tool.invoke(ctx, input("f.txt", "zzz-not-there", "bye", null)));
        assertTrue(e.getMessage().contains("不存在"));
        assertEquals("hello world", Files.readString(file, StandardCharsets.UTF_8), "被拒绝时不应改动文件");
    }

    /** 原子落盘后不得残留 .tmp 临时文件(审查 P0)。 */
    @Test
    void editLeavesNoTempFile() throws Exception {
        Path file = write("f.txt", "hello world");
        EditTool tool = new EditTool();
        ToolContext ctx = new ToolContext(dir, readCache(file));

        tool.invoke(ctx, input("f.txt", "hello", "bye", null));

        assertFalse(Files.exists(dir.resolve("f.txt.tmp")), "Edit 原子落盘后不应残留 .tmp");
        assertEquals("bye world", Files.readString(file, StandardCharsets.UTF_8));
    }
}
