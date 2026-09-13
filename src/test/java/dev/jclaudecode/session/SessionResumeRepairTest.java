package dev.jclaudecode.session;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;
import dev.jclaudecode.model.Role;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 审查 §2.16(round 489):resume 必须修复历史里未配对的 tool_use。
 *
 * <p><b>要守的能力</b>:进程在"assistant(tool_use) 已落盘、tool_result 还没落盘"之间被杀时,
 * 转写文件里会留下孤儿 tool_use。Anthropic 要求 tool_use 必须紧跟配对的 tool_result,
 * 违反直接 400 且不重试 —— 不修,这个会话就再也用不了。
 */
class SessionResumeRepairTest {

    @TempDir
    Path dir;

    private static Message assistantToolUse(String id) {
        ObjectNode input = JsonNodeFactory.instance.objectNode();
        input.put("file_path", "x.txt");
        return Message.assistant(List.of(new ContentBlock.ToolUse(id, "Read", input)));
    }

    /** 找出所有"发出去但没有结果"的 tool_use id(即会触发 API 400 的那些)。 */
    private static Set<String> orphanIds(List<Message> messages) {
        Set<String> outstanding = new LinkedHashSet<>();
        Set<String> orphans = new LinkedHashSet<>();
        for (Message message : messages) {
            if (message.role() == Role.ASSISTANT) {
                orphans.addAll(outstanding);
                outstanding.clear();
                for (ContentBlock block : message.content()) {
                    if (block instanceof ContentBlock.ToolUse toolUse) {
                        outstanding.add(toolUse.id());
                    }
                }
            } else {
                for (ContentBlock block : message.content()) {
                    if (block instanceof ContentBlock.ToolResult result) {
                        outstanding.remove(result.toolUseId());
                    }
                }
            }
        }
        orphans.addAll(outstanding);
        return orphans;
    }

    @Test
    void interruptedBeforeToolResultIsRepaired() throws Exception {
        Path file = dir.resolve("s.jsonl");
        Session session = Session.open(file);
        session.add(Message.userText("读一下 x.txt"));
        session.add(assistantToolUse("call_x"));
        // 此刻的磁盘状态正是"执行工具时被杀":assistant(tool_use) 已落盘,tool_result 没有

        Session resumed = Session.resume(file);

        assertEquals(3, resumed.messages().size(), "应补出一条占位结果消息");
        Message filled = resumed.messages().get(2);
        assertEquals(Role.USER, filled.role());
        List<ContentBlock> blocks = filled.content();
        assertEquals(1, blocks.size());
        ContentBlock.ToolResult result = (ContentBlock.ToolResult) blocks.get(0);
        assertEquals("call_x", result.toolUseId());
        assertTrue(result.isError(), "占位结果必须是 is_error,让模型知道这次调用没成功");
        assertTrue(orphanIds(resumed.messages()).isEmpty(),
                "修复后不应再有孤儿 tool_use,否则下一轮必 400");
    }

    @Test
    void completeHistoryIsLeftAlone() throws Exception {
        Path file = dir.resolve("s.jsonl");
        Session session = Session.open(file);
        session.add(Message.userText("读一下"));
        session.add(assistantToolUse("call_1"));
        session.add(new Message(Role.USER,
                List.of(new ContentBlock.ToolResult("call_1", "内容", false))));
        session.add(Message.assistant(List.of(new ContentBlock.Text("好了"))));

        Session resumed = Session.resume(file);

        assertEquals(4, resumed.messages().size(), "完整历史不应被插入任何消息");
        assertTrue(orphanIds(resumed.messages()).isEmpty());
    }

    @Test
    void midHistoryOrphanIsRepairedToo() throws Exception {
        // 手工构造:中间某条 assistant 的 tool_use 后面直接跟了另一条 assistant
        // (等价于 tool_result 那一行损坏被跳过的情形)
        Path file = dir.resolve("s.jsonl");
        Session session = Session.open(file);
        session.add(Message.userText("q1"));
        session.add(assistantToolUse("call_1"));
        session.add(assistantToolUse("call_2"));
        session.add(new Message(Role.USER,
                List.of(new ContentBlock.ToolResult("call_2", "结果", false))));

        Session resumed = Session.resume(file);

        assertTrue(orphanIds(resumed.messages()).isEmpty(),
                "call_1 应有占位结果: " + orphanIds(resumed.messages()));
        assertEquals(5, resumed.messages().size());
    }

    @Test
    void repairIsIdempotentAcrossResumes() throws Exception {
        Path file = dir.resolve("s.jsonl");
        Session session = Session.open(file);
        session.add(Message.userText("q"));
        session.add(assistantToolUse("call_x"));

        int first = Session.resume(file).messages().size();
        int second = Session.resume(file).messages().size();

        assertEquals(first, second, "修复只改内存不落盘,重复 resume 结果必须一致");
        List<Message> all = new ArrayList<>(Session.resume(file).messages());
        assertTrue(orphanIds(all).isEmpty());
        assertFalse(all.isEmpty());
    }
}
