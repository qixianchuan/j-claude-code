package dev.jclaudecode.loop;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.jclaudecode.TestProvider;
import dev.jclaudecode.llm.AssistantTurn;
import dev.jclaudecode.llm.ChatProvider;
import dev.jclaudecode.llm.TurnRequest;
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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 孤儿 tool_use 兜底(notes/336,round 396;外部 review P1):
 * 停因不是 tool_use 但本轮产出了 tool_use 块时,必须补配对的 is_error tool_result,
 * 否则下一轮请求带着未配对的 tool_use 发出去必 400,会话永久卡死。
 */
class AgentLoopOrphanToolUseTest {

    /** 产出 tool_use 块却把停因标成 end_turn:模拟流被截断 / 兼容后端 finish_reason 标错。 */
    static final class MismatchedStopReasonProvider extends TestProvider {

        MismatchedStopReasonProvider() {
            super(false);
        }

        @Override
        public AssistantTurn stream(TurnRequest request, ChatProvider.Listener listener) {
            if (request.tools().isEmpty()) {
                return new AssistantTurn(List.of(new ContentBlock.Text("摘要")), "end_turn");
            }
            ObjectNode input = JsonNodeFactory.instance.objectNode().put("file_path", "a.txt");
            return new AssistantTurn(
                    List.of(new ContentBlock.ToolUse("call_orphan", "Read", input)),
                    "end_turn");   // ← 与 blocks 不一致的停因,正是缺陷触发条件
        }
    }

    /** 校验会话不变量:每个 tool_use 都能在紧随其后的 user 消息里找到配对 tool_result。 */
    private static void assertNoOrphanToolUse(List<Message> messages) {
        Set<String> open = new HashSet<>();
        List<String> unmatched = new ArrayList<>();
        for (Message m : messages) {
            if (m.role() == Role.ASSISTANT) {
                for (ContentBlock b : m.content()) {
                    if (b instanceof ContentBlock.ToolUse tu) {
                        open.add(tu.id());
                    }
                }
            } else if (m.role() == Role.USER) {
                for (ContentBlock b : m.content()) {
                    if (b instanceof ContentBlock.ToolResult tr) {
                        if (!open.remove(tr.toolUseId())) {
                            unmatched.add("结果无对应调用: " + tr.toolUseId());
                        }
                    }
                }
            }
        }
        for (String id : open) {
            unmatched.add("调用无对应结果: " + id);
        }
        assertTrue(unmatched.isEmpty(), "会话存在未配对的 tool_use/tool_result: " + unmatched);
    }

    @Test
    void orphanToolUseGetsErrorToolResult(@TempDir Path dir) throws Exception {
        ToolRegistry registry = new ToolRegistry();
        registry.register(new ReadTool());
        Session session = Session.open(dir.resolve("s.jsonl"));
        AgentLoop loop = new AgentLoop(new MismatchedStopReasonProvider(), registry,
                PermissionGate.defaults(), Approver.alwaysAllow(), session, dir, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS);

        AgentLoop.TurnResult result = loop.runOnce("读一下 a.txt", delta -> {
        });

        assertEquals("end_turn", result.stopReason(), "停因应原样返回给调用方");

        List<Message> messages = session.messages();
        assertNoOrphanToolUse(messages);

        // 形态断言:紧跟 assistant(tool_use) 的 user 消息里是 is_error 的 tool_result
        ContentBlock.ToolResult tr = messages.stream()
                .filter(m -> m.role() == Role.USER)
                .flatMap(m -> m.content().stream())
                .filter(b -> b instanceof ContentBlock.ToolResult)
                .map(b -> (ContentBlock.ToolResult) b)
                .findFirst()
                .orElseThrow(() -> new AssertionError("缺少兜底 tool_result,会话将永久 400"));
        assertEquals("call_orphan", tr.toolUseId());
        assertTrue(tr.isError(), "兜底结果必须标 is_error,告诉模型这次调用没真的执行");
        assertTrue(tr.content().contains("未执行"), "文案要能自解释: " + tr.content());
    }

    @Test
    void normalEndTurnWithoutToolUseStaysUntouched(@TempDir Path dir) throws Exception {
        // 反向断言:纯文本回复不应被塞入任何 tool_result(避免兜底逻辑误伤正常路径)
        ToolRegistry registry = new ToolRegistry();
        registry.register(new ReadTool());
        Session session = Session.open(dir.resolve("s.jsonl"));
        TestProvider provider = new TestProvider(false);
        provider.mainReply = "直接答复";
        AgentLoop loop = new AgentLoop(provider, registry, PermissionGate.defaults(),
                Approver.alwaysAllow(), session, dir, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS);

        AgentLoop.TurnResult result = loop.runOnce("聊两句", delta -> {
        });

        assertEquals("直接答复", result.finalText());
        assertTrue(session.messages().stream()
                        .flatMap(m -> m.content().stream())
                        .noneMatch(b -> b instanceof ContentBlock.ToolResult),
                "无 tool_use 时不应产生任何 tool_result");
    }
}
