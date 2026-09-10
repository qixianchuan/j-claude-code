package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 子代理派发工具(notes/323):契约、入参校验、runner 接缝、错误转 ToolException。 */
class TaskToolTest {

    private static ToolContext ctx() {
        return new ToolContext(Path.of("."));
    }

    private static ObjectNode input(String prompt, String subagent) {
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        if (prompt != null) {
            node.put("prompt", prompt);
        }
        if (subagent != null) {
            node.put("subagent", subagent);
        }
        return node;
    }

    @Test
    void delegatesToRunnerAndPrefixesResult() throws Exception {
        AtomicReference<String> seenPrompt = new AtomicReference<>();
        AtomicReference<String> seenAgent = new AtomicReference<>();
        TaskTool tool = new TaskTool((subagent, prompt) -> {
            seenAgent.set(subagent);
            seenPrompt.set(prompt);
            return "调研结论:共 3 个入口";
        });

        ToolResult result = tool.invoke(ctx(), input("找出 main 入口", "explore"));

        assertEquals("explore", seenAgent.get());
        assertEquals("找出 main 入口", seenPrompt.get());
        assertEquals("[explore] 调研结论:共 3 个入口", result.content());
    }

    @Test
    void missingPromptThrowsToolException() {
        TaskTool tool = new TaskTool((s, p) -> "不应被调用");

        ToolException e = assertThrows(ToolException.class, () -> tool.invoke(ctx(), input(null, null)));
        assertTrue(e.getMessage().contains("prompt"));
        // 空白 prompt 同样拒绝
        assertThrows(ToolException.class, () -> tool.invoke(ctx(), input("   ", null)));
        // null input 同样拒绝
        assertThrows(ToolException.class, () -> tool.invoke(ctx(), null));
    }

    @Test
    void blankRunnerResultThrows() {
        TaskTool tool = new TaskTool((s, p) -> "  ");

        ToolException e = assertThrows(ToolException.class,
                () -> tool.invoke(ctx(), input("任务", null)));
        assertTrue(e.getMessage().contains("未返回任何结论"));
    }

    @Test
    void runnerFailureWrapsAsToolException() {
        TaskTool tool = new TaskTool((s, p) -> {
            throw new IllegalStateException("模型连接失败");
        });

        ToolException e = assertThrows(ToolException.class,
                () -> tool.invoke(ctx(), input("任务", null)));
        assertTrue(e.getMessage().contains("子任务失败"));
        assertTrue(e.getMessage().contains("模型连接失败"));
    }

    @Test
    void unknownSubagentRejectedByRunner() {
        TaskTool tool = new TaskTool((s, p) -> {
            throw new IllegalArgumentException("未知子代理: hacker");
        });

        ToolException e = assertThrows(ToolException.class,
                () -> tool.invoke(ctx(), input("任务", "hacker")));
        assertTrue(e.getMessage().contains("未知子代理"));
    }

    @Test
    void specIsReadOnlyAndDeclared() {
        TaskTool tool = new TaskTool((s, p) -> "ok");
        ToolSpec spec = tool.spec();
        assertEquals("task", spec.name());
        assertTrue(spec.readOnly(), "子代理是只读探索,必须标 readOnly 以获得并行/自动放行");
        assertTrue(spec.description().contains("只调研"), "description 必须声明用途边界");
        assertTrue(spec.parameters().has("properties"), "schema 必须带 properties");
    }
}
