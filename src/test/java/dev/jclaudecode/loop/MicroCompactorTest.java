package dev.jclaudecode.loop;

import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;
import dev.jclaudecode.model.Role;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 微压缩测试(notes/11 §5):清空旧 tool_result 内容,保留最近 KEEP_RECENT=4 条不动。 */
class MicroCompactorTest {

    /** 保护窗口大小,与 MicroCompactor.KEEP_RECENT 一致(常量私有,此处镜像一份用于断言)。 */
    private static final int KEEP_RECENT = 4;

    private static Message toolResult(String id, String content) {
        return new Message(Role.USER, ContentBlock.ToolResult.ok(id, content));
    }

    private static Message text(String s) {
        return Message.userText(s);
    }

    /** 造一条够长的工具输出(微压缩的对象往往是这类长输出)。 */
    private static String longOutput() {
        return "x".repeat(2000);
    }

    @Test
    void returnsOriginalWhenTooFewMessages() {
        List<Message> empty = List.of();
        assertSame(empty, MicroCompactor.microcompact(empty), "空列表原样返回");

        List<Message> three = List.of(text("a"), text("b"), toolResult("t1", longOutput()));
        assertSame(three, MicroCompactor.microcompact(three), "3 条 < 阈值,原样返回");

        // 恰好等于阈值(4 条)也走"不值得压缩"分支:size <= KEEP_RECENT
        List<Message> four = List.of(text("a"), text("b"), text("c"), toolResult("t1", longOutput()));
        assertSame(four, MicroCompactor.microcompact(four), "size == KEEP_RECENT 时同样原样返回");
    }

    @Test
    void keepsRecentMessagesIntact() {
        List<Message> msgs = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            msgs.add(text("旧消息 " + i));
        }
        msgs.add(toolResult("t-new", "最近的工具输出,必须原样保留"));
        msgs.add(Message.assistant(List.of(new ContentBlock.Text("最近回答 1"))));
        msgs.add(text("最近提问"));
        msgs.add(Message.assistant(List.of(new ContentBlock.Text("最近回答 2"))));

        List<Message> result = MicroCompactor.microcompact(msgs);
        assertEquals(msgs.size(), result.size(), "微压缩不改变消息条数");
        int start = msgs.size() - KEEP_RECENT;
        for (int i = start; i < msgs.size(); i++) {
            assertSame(msgs.get(i), result.get(i), "最近 " + KEEP_RECENT + " 条应逐条原样保留,index=" + i);
        }
        ContentBlock recent = result.get(start).content().get(0);
        assertEquals("最近的工具输出,必须原样保留",
                ((ContentBlock.ToolResult) recent).content(), "保护窗口内的 tool_result 内容不动");
    }

    @Test
    void clearsOldToolResults() {
        List<Message> msgs = new ArrayList<>();
        msgs.add(toolResult("t1", longOutput()));   // 旧:应被清除
        msgs.add(text("早期提问"));
        msgs.add(text("又一条早期提问"));
        msgs.add(Message.assistant(List.of(new ContentBlock.Text("早期回答"))));
        msgs.add(Message.assistant(List.of(new ContentBlock.Text("最近回答"))));
        msgs.add(text("最近提问"));

        List<Message> result = MicroCompactor.microcompact(msgs);

        ContentBlock first = result.get(0).content().get(0);
        assertTrue(first instanceof ContentBlock.ToolResult, "第 0 条仍是 tool_result 块(类型不变)");
        ContentBlock.ToolResult tr = (ContentBlock.ToolResult) first;
        assertNotEquals(longOutput(), tr.content(), "旧工具输出应已被替换");
        assertTrue(tr.content().contains("已清除"), "应替换为占位符,实际:" + tr.content());
        assertEquals("t1", tr.toolUseId(), "tool_use_id 必须保留以便配对");
        assertFalse(tr.isError(), "isError 标志应原样保留");

        // 旧段里没有 tool_result 的消息不受影响(同一对象复用)
        assertSame(msgs.get(1), result.get(1), "无 tool_result 的旧消息原样保留");
        assertEquals(1, MicroCompactor.countCompacted(msgs, result), "只清除了 1 处旧工具结果");
    }

    @Test
    void countCompactedIsZeroWhenNothingChanged() {
        // 场景一:消息太少直接返回原列表 → 无压缩
        List<Message> few = List.of(text("a"), text("b"), text("c"));
        assertEquals(0, MicroCompactor.countCompacted(few, MicroCompactor.microcompact(few)));

        // 场景二:消息够多但没有任何 tool_result → 新列表内容全等 → 仍为 0
        List<Message> msgs = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            msgs.add(i % 2 == 0 ? text("用户消息 " + i)
                    : Message.assistant(List.of(new ContentBlock.Text("助手消息 " + i))));
        }
        List<Message> result = MicroCompactor.microcompact(msgs);
        assertEquals(0, MicroCompactor.countCompacted(msgs, result), "纯文本会话无可压缩项");

        // 场景三:tool_result 只存在于保护窗口内 → 不动,计数 0
        List<Message> recentOnly = new ArrayList<>(List.of(text("a"), text("b"), text("c"), text("d")));
        recentOnly.add(toolResult("t1", longOutput()));
        assertEquals(0, MicroCompactor.countCompacted(recentOnly, MicroCompactor.microcompact(recentOnly)));
    }

    @Test
    void countCompactedThrowsOnNullToolResultContent() {
        // 已知行为:countCompacted 用 ot.content().equals(...) 比较,原始 content 为 null 时会 NPE。
        // 此处不改主源码,仅用断言把现状固化下来(真实链路里 tool_result 内容不会是 null)。
        List<Message> original = new ArrayList<>();
        original.add(new Message(Role.USER, new ContentBlock.ToolResult("t1", null, false)));
        for (int i = 0; i < 5; i++) {
            original.add(text("后续消息 " + i));
        }
        List<Message> compacted = MicroCompactor.microcompact(original);

        assertThrows(NullPointerException.class,
                () -> MicroCompactor.countCompacted(original, compacted),
                "原始 tool_result 的 content 为 null 时,countCompacted 会 NPE(现状记录)");
    }
}
