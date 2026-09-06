package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Bash 超时参数测试(notes/29 D1/D2/D4):
 * 上限常量 > 默认常量(官方 600s/120s)、schema 描述含默认与上限与 env 提示、
 * 短命令带 timeout 真实执行、Bash 不依赖 fileState(与 Edit/Write 不同)。
 * 注:env 在 JVM 运行中不可改,System.getenv 只读 → env 分支语义(负数/非数字回落)
 * 由 defaultTimeoutMs/maxTimeoutMs 实现保证,不做进程级 env 注入测试。
 */
class BashTimeoutTest {

    @TempDir
    Path dir;

    @Test
    void maxCeilingIsAboveDefault() {
        assertTrue(BashTool.MAX_TIMEOUT_MS > BashTool.DEFAULT_TIMEOUT_MS,
                "上限应大于默认(官方 600s > 120s)");
        assertEquals(600_000L, BashTool.MAX_TIMEOUT_MS);
        assertEquals(120_000L, BashTool.DEFAULT_TIMEOUT_MS);
    }

    @Test
    void schemaDescribesDefaultAndCeiling() {
        BashTool tool = new BashTool();
        String desc = tool.spec().parameters().path("properties").path("timeout").path("description").asText();
        assertTrue(desc.contains("120000"), "schema 描述应含默认超时");
        assertTrue(desc.contains("600000"), "schema 描述应含上限");
        assertTrue(desc.contains("JCC_BASH_MAX_TIMEOUT_MS"), "schema 描述应提及 env 覆盖");
    }

    @Test
    void timeoutRunsShortCommand() throws Exception {
        BashTool tool = new BashTool();
        ToolContext ctx = new ToolContext(dir, new FileStateCache());
        var node = JsonNodeFactory.instance.objectNode();
        node.put("command", "echo hi-from-bash");
        node.put("timeout", 5_000L);
        ToolResult result = tool.invoke(ctx, node);
        assertTrue(result.content().contains("hi-from-bash"));
        assertTrue(result.content().contains("[exit 0]"));
    }

    @Test
    void bashDoesNotRequireFileState() throws Exception {
        // Bash 不依赖 fileState:空缓存也可执行(与 Edit/Write 的 read-before-write 不同)
        BashTool tool = new BashTool();
        ToolContext ctx = new ToolContext(dir, new FileStateCache());
        var node = JsonNodeFactory.instance.objectNode();
        node.put("command", "pwd");
        ToolResult result = tool.invoke(ctx, node);
        assertTrue(result.content().contains("[exit 0]"));
    }
}
