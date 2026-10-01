package dev.jclaudecode.loop;

import dev.jclaudecode.llm.AssistantTurn;
import dev.jclaudecode.llm.ChatProvider;
import dev.jclaudecode.llm.ProviderInfo;
import dev.jclaudecode.llm.TurnRequest;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.tool.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * G15 闭环(notes/173):AgentLoop max_turns 提示文本断言。
 * 用每次返回 tool_use 的 provider 触发工具轮,验证 max_turns 耗尽提示含轮次信息。
 */
class MaxTurnsPromptTest {

    private static final AtomicInteger callCount = new AtomicInteger();

    /** 每次主调用都返回 count_call 工具请求 → 必进工具执行轮。 */
    private static final class ToolUseProvider implements ChatProvider {
        int calls;

        @Override public ProviderInfo info() {
            return new ProviderInfo("test", "test", "test-model");
        }

        @Override public AssistantTurn stream(TurnRequest request, ChatProvider.Listener listener) {
            calls++;
            String id = "tu-" + calls;
            return new AssistantTurn(
                    List.of(new ContentBlock.ToolUse(id, "count_call", JsonNodeFactory.instance.objectNode())),
                    "tool_use");
        }
    }

    private static ToolRegistry singleCallToolRegistry() {
        ToolRegistry reg = new ToolRegistry();
        reg.register(new Tool() {
            @Override public ToolSpec spec() {
                return new ToolSpec("count_call", "count each call",
                        JsonNodeFactory.instance.objectNode(), false, false);
            }
            @Override public ToolResult invoke(ToolContext ctx, JsonNode input) throws IOException {
                callCount.incrementAndGet();
                return ToolResult.of("ok-" + callCount.get());
            }
        });
        return reg;
    }

    @Test
    void maxTurnsPromptContainsHelpfulText(@TempDir Path dir) throws Exception {
        callCount.set(0);
        ToolUseProvider provider = new ToolUseProvider();
        ToolRegistry tools = singleCallToolRegistry();
        Session session = Session.create(dir);
        AgentLoop loop = new AgentLoop(provider, tools, PermissionGate.defaults(),
                Approver.alwaysAllow(), session, dir, "system", 1000, 1);

        AgentLoop.TurnResult result = loop.runOnce("test", null);

        assertNotNull(result);
        String text = result.finalText();
        assertNotNull(text);
        assertTrue(text.contains("已达工具轮次上限"),
                "max_turns 提示应含 '已达工具轮次上限'(notes/164 D1): " + text);
        assertTrue(text.contains("max_turns=1"),
                "max_turns 提示应含上限值(notes/164 D1): " + text);
        assertTrue(text.contains("/compact"),
                "max_turns 提示应含 /compact 建议(notes/164 D1): " + text);
        assertTrue(callCount.get() >= 1, "工具应至少执行一次: " + callCount.get());
        // max_turns=1 是最典型的"截断在工具轮次边界上"的路径:本用例此前只断言提示文案,
        // 完全没有验会话不变量 —— 若截断把 tool_use 落盘却没写回配对的 tool_result,
        // 它照样全绿,而下一次请求必然 400 且不可重试(notes/336 的永久卡死成因)。
        dev.jclaudecode.session.SessionSequenceAssert.assertLegal(session.messages(),
                "max_turns 截断后不得留下孤儿 tool_use");
    }
}
