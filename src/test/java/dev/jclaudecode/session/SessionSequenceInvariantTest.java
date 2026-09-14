package dev.jclaudecode.session;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.jclaudecode.TestProvider;
import dev.jclaudecode.llm.AssistantTurn;
import dev.jclaudecode.llm.ChatProvider;
import dev.jclaudecode.llm.TurnRequest;
import dev.jclaudecode.loop.AgentLoop;
import dev.jclaudecode.loop.Approver;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;
import dev.jclaudecode.model.Role;
import dev.jclaudecode.tool.PermissionGate;
import dev.jclaudecode.tool.ReadTool;
import dev.jclaudecode.tool.ToolRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opentest4j.AssertionFailedError;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 会话序列不变量的测试(round 499)。
 *
 * <p><b>本文件有一半是"校验器自身的反向用例"</b>:先证明
 * {@link SessionSequenceAssert} 能抓住每一条违规,再用它去断言真实路径产出的会话合法。
 * 少了前一半,一个"永远通过"的断言也会显得一切正常 —— 这正是本仓库反复踩过的假绿形态。
 *
 * <p>另一半才是真目的:把"会话序列合法性"从<b>某一条测试的顺带检查</b>
 * 提升为<b>跨路径共用的判据</b>。此前 tool_use 配对断言在两个测试类里各抄了一份
 * (逐字节相同,迟早漂移),而"首条必须 user"只在压缩边界上被守过,没有作为会话级不变量。
 */
class SessionSequenceInvariantTest {

    @TempDir
    Path dir;

    private static Message assistantToolUse(String id) {
        ObjectNode input = JsonNodeFactory.instance.objectNode();
        input.put("file_path", "x.txt");
        return Message.assistant(List.of(new ContentBlock.ToolUse(id, "Read", input)));
    }

    private static Message userToolResult(String id) {
        return new Message(Role.USER, List.of(new ContentBlock.ToolResult(id, "内容", false)));
    }

    // ---------- 反向用例:证明校验器真的在看(每条规则一个) ----------

    /** 规则 1:首条必须是 user —— 以 assistant 开头必须被抓。 */
    @Test
    void rejectsSequenceStartingWithAssistant() {
        List<Message> illegal = List.of(Message.assistant(List.of(new ContentBlock.Text("我先说"))));

        AssertionFailedError e = assertThrows(AssertionFailedError.class,
                () -> SessionSequenceAssert.assertLegal(illegal, "首条检查"));

        assertTrue(e.getMessage().contains("首条消息必须是 user"), e.getMessage());
    }

    /** 规则 2:tool_use 没有配对 tool_result 必须被抓(会话"永久卡死"的根因)。 */
    @Test
    void rejectsOrphanToolUse() {
        List<Message> illegal = List.of(
                Message.userText("读一下 x.txt"),
                assistantToolUse("call_x"));

        AssertionFailedError e = assertThrows(AssertionFailedError.class,
                () -> SessionSequenceAssert.assertLegal(illegal, "孤儿调用检查"));

        assertTrue(e.getMessage().contains("call_x"), "失败信息要指出是哪个 id: " + e.getMessage());
        assertTrue(e.getMessage().contains("没有配对 tool_result"), e.getMessage());
    }

    /** 规则 3:tool_result 没有配对 tool_use 同样非法(回退/软删把调用删了的形态)。 */
    @Test
    void rejectsResultWithoutCall() {
        List<Message> illegal = List.of(
                Message.userText("开始"),
                userToolResult("call_ghost"));

        AssertionFailedError e = assertThrows(AssertionFailedError.class,
                () -> SessionSequenceAssert.assertLegal(illegal, "无主结果检查"));

        assertTrue(e.getMessage().contains("call_ghost"), e.getMessage());
        assertTrue(e.getMessage().contains("找不到对应的 tool_use"), e.getMessage());
    }

    /** 规则 4:结果必须紧跟其调用 —— 中间插了别的消息必须被抓。 */
    @Test
    void rejectsResultNotImmediatelyAfterItsCall() {
        List<Message> illegal = List.of(
                Message.userText("读一下 x.txt"),
                assistantToolUse("call_x"),
                Message.assistant(List.of(new ContentBlock.Text("插一条别的"))), // ← 插入者
                userToolResult("call_x"));

        AssertionFailedError e = assertThrows(AssertionFailedError.class,
                () -> SessionSequenceAssert.assertLegal(illegal, "紧跟检查"));

        assertTrue(e.getMessage().contains("紧随"), e.getMessage());
    }

    // ---------- 正例:合法序列不得被误伤 ----------

    @Test
    void acceptsEmptyAndLegalSequences() {
        assertDoesNotThrow(() -> SessionSequenceAssert.assertLegal(List.of(), "空会话"),
                "空会话没有可违反的规则");
        assertDoesNotThrow(() -> SessionSequenceAssert.assertLegal(null, "null"));
        assertDoesNotThrow(() -> SessionSequenceAssert.assertLegal(List.of(
                Message.userText("读一下 x.txt"),
                assistantToolUse("call_x"),
                userToolResult("call_x"),
                Message.assistant(List.of(new ContentBlock.Text("读到了")))), "正常两轮"));
    }

    // ---------- 端到端:真实路径产出的会话必须合法 ----------

    /**
     * 真实一轮(含工具调用)跑完后,落进会话的序列必须合法。
     * 这里用"停因标错"的假 provider,顺带覆盖孤儿回填路径(notes/336)。
     */
    @Test
    void realTurnWithToolCallProducesLegalSequence() throws Exception {
        ToolRegistry registry = new ToolRegistry();
        registry.register(new ReadTool());
        Session session = Session.open(dir.resolve("s.jsonl"));
        AgentLoop loop = new AgentLoop(new MismatchedStopReasonProvider(), registry,
                PermissionGate.defaults(), Approver.alwaysAllow(), session, dir, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS);

        loop.runOnce("读一下 a.txt", delta -> {
        });

        SessionSequenceAssert.assertLegal(session.messages(), "真实一轮(含工具调用)");
    }

    /** resume 修复孤儿 tool_use 之后,序列也必须合法(round 489 的修复路径)。 */
    @Test
    void resumedSessionAfterRepairIsLegal() throws Exception {
        Path file = dir.resolve("s.jsonl");
        Session session = Session.open(file);
        session.add(Message.userText("读一下 x.txt"));
        session.add(assistantToolUse("call_x"));
        // 磁盘状态正是"执行工具时被杀":assistant(tool_use) 已落盘,tool_result 没有

        Session resumed = Session.resume(file);

        SessionSequenceAssert.assertLegal(resumed.messages(), "resume 修复之后");
    }

    /** 产出 tool_use 却把停因标成 end_turn:模拟流被截断 / 兼容后端 finish_reason 标错。 */
    private static final class MismatchedStopReasonProvider extends TestProvider {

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
                    "end_turn");
        }
    }
}
