package dev.jclaudecode.session;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;
import dev.jclaudecode.model.Role;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 会话回退 rewindTurns(notes/322,学自 soloncode-ref SessionRewindService)。 */
class SessionRewindTest {

    private static Message userText(String text) {
        return Message.userText(text);
    }

    /** 构造一条含 tool_use 的 assistant 消息。 */
    private static Message assistantWithToolUse(String id) {
        ObjectNode input = JsonNodeFactory.instance.objectNode().put("cmd", "ls");
        return Message.assistant(List.of(new ContentBlock.ToolUse(id, "bash", input)));
    }

    /** 构造一条纯 tool_result 载体的 user 消息(不得成为锚点)。 */
    private static Message userToolResult(String toolUseId) {
        return new Message(Role.USER,
                List.of(new ContentBlock.ToolResult(toolUseId, "ok", false)));
    }

    @Test
    void rewindLastTurnRemovesFullExchange(@TempDir Path dir) throws IOException {
        Session session = Session.open(dir.resolve("s.jsonl"));
        session.add(userText("第一问"));
        session.add(assistantWithToolUse("t1"));
        session.add(userToolResult("t1"));
        session.add(Message.assistant(List.of(new ContentBlock.Text("第一答"))));
        session.add(userText("第二问"));
        session.add(Message.assistant(List.of(new ContentBlock.Text("第二答"))));

        int removed = session.rewindTurns(1);

        // 第二问 + 第二答被删,剩余最后一轮的答复是第一答
        assertEquals(2, removed);
        assertEquals(4, session.messages().size());
        assertEquals("第一答", lastText(session.messages()));
        // 落盘一致:resume 后无第二问
        Session resumed = Session.resume(dir.resolve("s.jsonl"));
        assertTrue(resumed.messages().stream().noneMatch(m ->
                m.role() == Role.USER && m.content().stream().anyMatch(b ->
                        b instanceof ContentBlock.Text t && t.text().equals("第二问"))));
        // 保留侧 tool 配对完整:t1 的 use/result 都在
        assertTrue(resumed.messages().stream().anyMatch(m ->
                m.role() == Role.ASSISTANT && m.content().stream().anyMatch(
                        b -> b instanceof ContentBlock.ToolUse)));
        assertTrue(resumed.messages().stream().anyMatch(m ->
                m.role() == Role.USER && m.content().stream().anyMatch(
                        b -> b instanceof ContentBlock.ToolResult tr && tr.toolUseId().equals("t1"))));
    }

    @Test
    void rewindMultipleTurns(@TempDir Path dir) throws IOException {
        Session session = Session.open(dir.resolve("s.jsonl"));
        session.add(userText("问1"));
        session.add(Message.assistant(List.of(new ContentBlock.Text("答1"))));
        session.add(userText("问2"));
        session.add(Message.assistant(List.of(new ContentBlock.Text("答2"))));
        session.add(userText("问3"));
        session.add(Message.assistant(List.of(new ContentBlock.Text("答3"))));

        int removed = session.rewindTurns(2);

        assertEquals(4, removed); // 问2/答2/问3/答3
        assertEquals(2, session.messages().size());
        Session resumed = Session.resume(dir.resolve("s.jsonl"));
        assertEquals(2, resumed.messages().size());
        assertEquals("答1", lastText(resumed.messages()));
    }

    @Test
    void rewindMoreThanTurnsClearsSession(@TempDir Path dir) throws IOException {
        Session session = Session.open(dir.resolve("s.jsonl"));
        session.add(userText("问1"));
        session.add(Message.assistant(List.of(new ContentBlock.Text("答1"))));

        int removed = session.rewindTurns(5);

        assertEquals(2, removed);
        assertTrue(session.messages().isEmpty());
        Session resumed = Session.resume(dir.resolve("s.jsonl"));
        assertTrue(resumed.messages().isEmpty(), "超过轮数时回退到空会话");
    }

    @Test
    void toolResultCarrierNeverAnchors(@TempDir Path dir) throws IOException {
        Session session = Session.open(dir.resolve("s.jsonl"));
        session.add(userText("问1"));
        session.add(assistantWithToolUse("t1"));
        session.add(userToolResult("t1")); // 纯 tool_result 载体:不能当锚点
        session.add(Message.assistant(List.of(new ContentBlock.Text("答1"))));

        int removed = session.rewindTurns(1);

        // 锚点是"问1"(倒数第一个用户输入轮),删除问1 及其后全部 4 条
        assertEquals(4, removed);
        assertTrue(session.messages().isEmpty());
    }

    @Test
    void steerInjectedMessageCountsAsTurn(@TempDir Path dir) throws IOException {
        Session session = Session.open(dir.resolve("s.jsonl"));
        session.add(userText("原始问"));
        session.add(assistantWithToolUse("t1"));
        session.add(userToolResult("t1"));
        session.add(userText("[用户实时补充] 补充指令")); // steer 注入:也是一次用户输入轮
        session.add(Message.assistant(List.of(new ContentBlock.Text("终答"))));

        int removed = session.rewindTurns(1);

        // steer 轮是最近一次用户输入,与终答一起被回退;工具链完整保留
        assertEquals(2, removed);
        assertEquals(3, session.messages().size());
        Session resumed = Session.resume(dir.resolve("s.jsonl"));
        assertTrue(resumed.messages().stream().noneMatch(m ->
                m.role() == Role.USER && m.content().stream().anyMatch(b ->
                        b instanceof ContentBlock.Text t && t.text().contains("补充指令"))),
                "steer 轮作为最近用户输入应被回退删除");
        assertEquals("原始问", lastText(resumed.messages()));
    }

    @Test
    void invalidArgsAndEmptySession(@TempDir Path dir) throws IOException {
        Session session = Session.open(dir.resolve("s.jsonl"));
        assertEquals(0, session.rewindTurns(0));
        assertEquals(0, session.rewindTurns(-1));
        assertTrue(session.messages().isEmpty());
        // 空会话回退也是 0
        session.add(userText("问"));
        session.rewindTurns(1);
        assertEquals(0, session.rewindTurns(1));
    }

    private static String lastText(List<Message> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            Message m = messages.get(i);
            for (ContentBlock b : m.content()) {
                if (b instanceof ContentBlock.Text t) {
                    return t.text();
                }
            }
        }
        return null;
    }
}
