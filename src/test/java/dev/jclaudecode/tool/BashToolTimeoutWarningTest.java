package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * BashTool timeout 范围验证测试(notes/57):
 * 超限截断后输出含提示;未超限无提示。
 */
class BashToolTimeoutWarningTest {

    @TempDir
    Path tmpDir;

    @Test
    void overMaxTimeoutShowsWarning() throws Exception {
        BashTool tool = new BashTool();
        JsonNode input = JsonNodeFactory.instance.objectNode()
                .put("command", "echo ok")
                .put("timeout", 999_999_999L); // 远超上限 600000
        ToolContext ctx = new ToolContext(tmpDir, new FileStateCache());
        ToolResult result = tool.invoke(ctx, input);
        assertTrue(result.content().contains("截断到"),
                "超限应含截断提示: " + result.content());
        // token 预算说明仅在命令实际被超时终止时出现(timedOut 分支),截断分支不触发
    }

    @Test
    void withinMaxTimeoutNoWarning() throws Exception {
        BashTool tool = new BashTool();
        JsonNode input = JsonNodeFactory.instance.objectNode()
                .put("command", "echo ok")
                .put("timeout", 5000L); // 未超上限
        ToolContext ctx = new ToolContext(tmpDir, new FileStateCache());
        ToolResult result = tool.invoke(ctx, input);
        assertFalse(result.content().contains("截断到"),
                "未超限不应含截断提示: " + result.content());
    }

    @Test
    void timedOutShowsUnifiedPrefix() throws Exception {
        // R229(notes/181 D3):真正触发 timedOut 分支 → 断言 [超时] 统一前缀
        BashTool tool = new BashTool();
        JsonNode input = JsonNodeFactory.instance.objectNode()
                .put("command", "sleep 3")
                .put("timeout", 200L); // 远小于 sleep 3,必超时
        ToolContext ctx = new ToolContext(tmpDir, new FileStateCache());
        ToolResult result = tool.invoke(ctx, input);
        assertTrue(result.content().contains("[超时]"),
                "超时警告应含 [超时] 前缀(notes/181 D1): " + result.content());
        assertTrue(result.content().contains("200ms"),
                "超时警告应含实际超时值(notes/181 D1): " + result.content());
    }
}
