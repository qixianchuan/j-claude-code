package dev.jclaudecode.loop;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.jclaudecode.TestProvider;
import dev.jclaudecode.llm.AssistantTurn;
import dev.jclaudecode.llm.ChatProvider;
import dev.jclaudecode.llm.TurnRequest;
import dev.jclaudecode.llm.Usage;
import dev.jclaudecode.llm.UsageTracker;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;
import dev.jclaudecode.model.Role;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.tool.PermissionGate;
import dev.jclaudecode.tool.ReadTool;
import dev.jclaudecode.tool.ToolRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 预算熔断(notes/337,学自 soloncode-ref --max-budget-usd / 退出码 4):
 * 超限即停,且同样要回填孤儿 tool_result,否则 --resume 进来必 400。
 */
class AgentLoopBudgetTest {

    /** 价格拉到极高 + 预算极小 → 第一轮必然超限。 */
    private static UsageTracker tinyBudget() {
        return new UsageTracker(Map.of(
                "JCC_PRICE_INPUT_PER_MTOK", "1000000",
                "JCC_PRICE_OUTPUT_PER_MTOK", "1000000",
                "JCC_MAX_BUDGET_USD", "0.000001"));
    }

    /** 回 tool_use 且停因 tool_use(正常工具轮)。 */
    static final class ToolUseProvider extends TestProvider {
        ToolUseProvider() {
            super(false);
        }

        @Override
        public AssistantTurn stream(TurnRequest request, ChatProvider.Listener listener) {
            if (request.tools().isEmpty()) {
                return new AssistantTurn(List.of(new ContentBlock.Text("摘要")), "end_turn");
            }
            ObjectNode input = JsonNodeFactory.instance.objectNode().put("file_path", "a.txt");
            return new AssistantTurn(List.of(new ContentBlock.ToolUse("call_b", "Read", input)), "tool_use");
        }
    }

    @Test
    void stopsWithBudgetExceededBeforeExecutingTool(@TempDir Path dir) throws Exception {
        ToolRegistry registry = new ToolRegistry();
        registry.register(new ReadTool());
        Session session = Session.open(dir.resolve("s.jsonl"));
        AgentLoop loop = new AgentLoop(new ToolUseProvider(), registry, PermissionGate.defaults(),
                Approver.alwaysAllow(), session, dir, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS);
        loop.setUsageTracker(tinyBudget());

        AgentLoop.TurnResult result = loop.runOnce("读文件", delta -> {
        });

        assertEquals("budget_exceeded", result.stopReason());
        assertTrue(result.finalText().contains("成本上限"));
        // 关键:工具没执行,但 assistant 消息已带着 tool_use 落盘 —— 必须有配对结果
        List<ContentBlock> lastUserBlocks = session.messages().stream()
                .filter(m -> m.role() == Role.USER)
                .reduce((a, b) -> b)
                .map(Message::content)
                .orElseThrow();
        ContentBlock.ToolResult tr = lastUserBlocks.stream()
                .filter(b -> b instanceof ContentBlock.ToolResult)
                .map(b -> (ContentBlock.ToolResult) b)
                .findFirst()
                .orElseThrow(() -> new AssertionError("预算熔断路径缺少孤儿 tool_result,会话将永久 400"));
        assertEquals("call_b", tr.toolUseId());
        assertTrue(tr.isError());
        assertTrue(tr.content().contains("成本上限"), "要说明为什么没执行: " + tr.content());
    }

    @Test
    void measuredUsageIsPreferredOverEstimation(@TempDir Path dir) throws Exception {
        // 供应商回了真实 usage 时,累计必须记在"实测"侧,而不是走估算
        ToolRegistry registry = new ToolRegistry();
        registry.register(new ReadTool());
        Session session = Session.open(dir.resolve("s.jsonl"));
        UsageTracker tracker = new UsageTracker(Map.of());   // 未配价格 → 不熔断
        // 显式回 usage 的 provider(覆盖 TestProvider 的固定返回,验证"实测优先")
        dev.jclaudecode.llm.ChatProvider chatty = new dev.jclaudecode.llm.ChatProvider() {
            @Override
            public dev.jclaudecode.llm.ProviderInfo info() {
                return new dev.jclaudecode.llm.ProviderInfo("t", "t", "m");
            }

            @Override
            public AssistantTurn stream(TurnRequest request, ChatProvider.Listener listener) {
                return new AssistantTurn(List.of(new ContentBlock.Text("答复")), "end_turn",
                        new Usage(1234, 56));
            }
        };
        AgentLoop loop = new AgentLoop(chatty, registry, PermissionGate.defaults(),
                Approver.alwaysAllow(), session, dir, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS);
        loop.setUsageTracker(tracker);

        loop.runOnce("聊两句", delta -> {
        });

        assertEquals(1, tracker.measuredTurns(), "有实测就不该退化成估算");
        assertEquals(0, tracker.estimatedTurns());
        assertEquals(1234, tracker.totalInput());
        assertEquals(56, tracker.totalOutput());
    }

    @Test
    void estimationKicksInWhenProviderGivesNoUsage(@TempDir Path dir) throws Exception {
        ToolRegistry registry = new ToolRegistry();
        registry.register(new ReadTool());
        Session session = Session.open(dir.resolve("s.jsonl"));
        UsageTracker tracker = new UsageTracker(Map.of());
        TestProvider provider = new TestProvider(false);
        provider.mainReply = "答复";
        AgentLoop loop = new AgentLoop(provider, registry, PermissionGate.defaults(),
                Approver.alwaysAllow(), session, dir, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS);
        loop.setUsageTracker(tracker);

        loop.runOnce("聊两句", delta -> {
        });

        assertEquals(0, tracker.measuredTurns());
        assertTrue(tracker.estimatedTurns() >= 1, "没有 usage 就必须估算,否则预算永远不触发");
        assertTrue(tracker.totalInput() > 0);
    }
}
