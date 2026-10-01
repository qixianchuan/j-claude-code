package dev.jclaudecode.loop;

import dev.jclaudecode.llm.AssistantTurn;
import dev.jclaudecode.llm.ChatProvider;
import dev.jclaudecode.llm.ProviderInfo;
import dev.jclaudecode.llm.TurnRequest;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Role;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.loop.AgentLoop;
import dev.jclaudecode.loop.Approver;
import dev.jclaudecode.tool.PermissionGate;
import dev.jclaudecode.tool.ReadTool;
import dev.jclaudecode.tool.ToolRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R456/R457(G84):会话取消端到端——协作式取消标志经 listener 传到 provider,
 * 取消后已产出的部分文本保留落盘,停因记 cancelled,不视为错误。
 */
class TurnCancelTest {

    /** 测试替身:推两段增量后检查取消标志,被取消则抛 CancellationException(模拟 provider 读循环)。 */
    private static final class CancellableProvider implements ChatProvider {
        AgentLoop loopRef;
        boolean sawCancel;
        /** 只在第一轮模拟用户按 ESC;后续轮不取消(验证标志清零)。 */
        boolean cancelOnNext = true;

        @Override
        public ProviderInfo info() {
            return new ProviderInfo("test", "test", "test-model");
        }

        @Override
        public AssistantTurn stream(TurnRequest request, ChatProvider.Listener listener) {
            listener.onTextDelta("部分输出第一段。");
            listener.onTextDelta("部分输出第二段。");
            if (cancelOnNext) {
                // 模拟用户此刻按下 ESC
                loopRef.cancelCurrentTurn();
                cancelOnNext = false;
            }
            if (listener.isCancelled()) {
                sawCancel = true;
                throw new java.util.concurrent.CancellationException("用户取消了本轮");
            }
            return new AssistantTurn(List.of(new ContentBlock.Text("第二轮正常完成。")),
                    "end_turn", null);
        }
    }

    @Test
    void cancelKeepsPartialOutputAndMarksCancelled(@TempDir Path dir) throws Exception {
        Session session = Session.create(dir);
        CancellableProvider provider = new CancellableProvider();
        ToolRegistry tools = new ToolRegistry();
        tools.register(new ReadTool());
        AgentLoop loop = new AgentLoop(provider, tools, PermissionGate.defaults(),
                Approver.alwaysAllow(), session, dir, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS);
        provider.loopRef = loop;

        AgentLoop.TurnResult result = loop.runOnce("写首诗", delta -> { });

        assertEquals("cancelled", result.stopReason(), "停因应记 cancelled");
        assertTrue(result.finalText().contains("部分输出第一段。"),
                "已产出的部分文本应保留: " + result.finalText());
        assertTrue(result.finalText().contains("已由用户取消"), "应标注取消");
        assertTrue(provider.sawCancel, "取消标志应经 listener 传到 provider");
        // 部分文本应作为 assistant 消息落盘(下一轮请求合法携带)
        boolean persisted = session.messages().stream()
                .filter(m -> m.role() == Role.ASSISTANT)
                .anyMatch(m -> m.toJsonNode().toString().contains("部分输出第一段"));
        assertTrue(persisted, "部分输出应落盘进会话");

        // 取消后 loop 可继续正常使用(标志被下一轮开头清零)
        loop.runOnce("继续", delta -> { });
        assertFalse(loop.isCancelRequested(), "下一轮开头取消标志应清零");

        // 取消也是截断路径:assistant 可能已带 tool_use 落盘,却没走到写回 tool_result。
        // 那样下一轮请求必 400 且不可重试(notes/336),故显式验会话不变量。
        dev.jclaudecode.session.SessionSequenceAssert.assertLegal(session.messages(),
                "取消 + 续跑之后不得留下孤儿 tool_use");
    }
}
