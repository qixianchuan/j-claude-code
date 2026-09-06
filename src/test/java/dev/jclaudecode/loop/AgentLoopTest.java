package dev.jclaudecode.loop;

import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** AgentLoop 纯逻辑测试:消息规范化与文本拼接。 */
class AgentLoopTest {

    @Test
    void normalizeMergesAdjacentSameRoleMessages() {
        List<Message> messages = List.of(
                Message.userText("u1"),
                Message.assistant(List.of(new ContentBlock.Text("a1"))),
                Message.userText("u2"),
                Message.userText("u3"));

        List<Message> normalized = AgentLoop.normalizeMessages(messages);
        assertEquals(3, normalized.size(), "u2/u3 应合并为一条 user 消息");
        assertEquals("user", normalized.get(0).role().apiName());
        assertEquals("assistant", normalized.get(1).role().apiName());
        assertEquals("user", normalized.get(2).role().apiName());
        assertEquals(2, normalized.get(2).content().size());
    }

    @Test
    void normalizeDropsEmptyMessages() {
        List<Message> messages = List.of(
                Message.userText("keep"),
                new Message(dev.jclaudecode.model.Role.USER, List.of()));
        List<Message> normalized = AgentLoop.normalizeMessages(messages);
        assertEquals(1, normalized.size());
    }

    @Test
    void textOfConcatenatesOnlyTextBlocks() {
        List<ContentBlock> blocks = List.of(
                new ContentBlock.Text("你好"),
                new ContentBlock.Text("世界"));
        assertEquals("你好世界", AgentLoop.textOf(blocks));
    }
}
