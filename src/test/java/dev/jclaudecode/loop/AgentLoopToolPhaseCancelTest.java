package dev.jclaudecode.loop;

import dev.jclaudecode.llm.ChatProvider;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.tool.PermissionGate;
import dev.jclaudecode.tool.Tool;
import dev.jclaudecode.tool.ToolContext;
import dev.jclaudecode.tool.ToolRegistry;
import dev.jclaudecode.tool.ToolResult;
import dev.jclaudecode.tool.ToolSpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R502:工具相位的 ESC 取消(候选池 #1)。
 *
 * <p>此前 cancelCurrentTurn 只被 provider 流逐帧检查,工具执行阶段按 ESC 无效 ——
 * 长批工具期间只能干等。现在 executeBatch 在工具边界检查取消:串行写工具不打断
 * 执行中的调用(协作式),但不再发起新工具;剩余槽位回填取消说明(配对完整),
 * 本轮以 "cancelled" 收尾,已产出的结果保留落盘。
 */
class AgentLoopToolPhaseCancelTest {

    /** 捕获 loop 实例(工具先于 loop 构造,invoke 时才能反查)。 */
    final AtomicReference<AgentLoop> loopRef = new AtomicReference<>();
    boolean secondToolRan;

    private Tool serialTool(String name, Runnable action) {
        return new Tool() {
            @Override
            public ToolSpec spec() {
                return new ToolSpec(name, "测试串行工具 " + name,
                        com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode(),
                        false, false);
            }

            @Override
            public ToolResult invoke(ToolContext ctx, com.fasterxml.jackson.databind.JsonNode input) {
                if (action != null) {
                    action.run();
                }
                return ToolResult.of("ok-" + name);
            }
        };
    }

    /** 脚本化 provider:首轮发两个串行工具调用,第二轮收尾(取消路径下不应到达)。 */
    private static final class ScriptedToolProvider implements ChatProvider {
        final dev.jclaudecode.llm.ProviderInfo info =
                new dev.jclaudecode.llm.ProviderInfo("test", "test", "test-model");
        final List<ContentBlock> firstTurn = new java.util.ArrayList<>();
        int mainCalls;

        @Override
        public dev.jclaudecode.llm.ProviderInfo info() {
            return info;
        }

        @Override
        public dev.jclaudecode.llm.AssistantTurn stream(
                dev.jclaudecode.llm.TurnRequest request, dev.jclaudecode.llm.ChatProvider.Listener listener) {
            mainCalls++;
            if (mainCalls == 1) {
                return new dev.jclaudecode.llm.AssistantTurn(firstTurn, "tool_use");
            }
            return new dev.jclaudecode.llm.AssistantTurn(
                    List.of(new ContentBlock.Text("处理完成。")), "end_turn");
        }
    }

    @Test
    void escDuringSerialToolPhaseStopsBatchAndKeepsResults(@TempDir Path dir) throws Exception {
        Session session = Session.open(dir.resolve("s.jsonl"));
        session.add(Message.userText("做两步"));
        ToolRegistry registry = new ToolRegistry();
        registry.register(serialTool("StepOne", () -> loopRef.get().cancelCurrentTurn()));
        registry.register(serialTool("StepTwo", () -> secondToolRan = true));

        ScriptedToolProvider provider = new ScriptedToolProvider();
        provider.firstTurn.add(ContentBlock.ToolUse.withInput("t-1", "StepOne",
                com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode()));
        provider.firstTurn.add(ContentBlock.ToolUse.withInput("t-2", "StepTwo",
                com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode()));

        AgentLoop loop = new AgentLoop(
                provider, registry, PermissionGate.defaults(), Approver.alwaysAllow(),
                session, dir, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS, ToolObserver.noop(),
                200_000, 20_000, 8_000, 4096);
        loopRef.set(loop);

        AgentLoop.TurnResult result = loop.runOnce("做两步", delta -> {
        });

        // 停因与范围:cancelled 收尾;第二轮推理不发生(第二轮 end_turn 不可达)
        assertEquals("cancelled", result.stopReason(), "停因应记 cancelled: " + result.stopReason());
        assertEquals(1, provider.mainCalls, "取消后不得再发起新一轮推理");
        assertFalse(secondToolRan, "取消后不得再执行新工具");

        // 配对完整 + 已产出结果保留 + 未执行槽位带取消说明
        List<Message> messages = session.messages();
        Message last = messages.get(messages.size() - 1);
        List<ContentBlock> content = last.content();
        assertEquals(2, content.size(), "两个 tool_use 都必须有配对结果(否则下轮 400)");
        ContentBlock.ToolResult r1 = (ContentBlock.ToolResult) content.get(0);
        ContentBlock.ToolResult r2 = (ContentBlock.ToolResult) content.get(1);
        assertEquals("t-1", r1.toolUseId());
        assertEquals("t-2", r2.toolUseId());
        assertTrue(r1.content().contains("ok-StepOne"), "已执行工具的真实结果应保留: " + r1.content());
        assertTrue(r2.content().contains("已取消"), "未执行槽位应有取消说明: " + r2.content());
        assertFalse(r2.content().contains("ok-StepTwo"), "取消的工具不得产出真实结果");
    }
}
