package dev.jclaudecode.loop;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;
import dev.jclaudecode.model.Role;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 审查 §2.5(round 489):压缩边界不得落在 assistant 上。
 *
 * <p><b>要守的能力</b>:{@code Session.compact} 只把保留段写回会话(不前置摘要消息),
 * 而 Anthropic 要求会话<b>首条必须是 user</b>。边界一旦落在 assistant 上,压缩后的会话
 * 就以 assistant 开头 —— 此后每一轮都以 400 失败、且 400 不重试,会话不可恢复。
 */
class CompactionBoundaryTest {

    private static Message userText(String text) {
        return new Message(Role.USER, List.of(new ContentBlock.Text(text)));
    }

    private static Message assistantText(String text) {
        return new Message(Role.ASSISTANT, List.of(new ContentBlock.Text(text)));
    }

    private static Message userToolResult(String id, String text) {
        return new Message(Role.USER, List.of(new ContentBlock.ToolResult(id, text, false)));
    }

    private static Message assistantToolUse(String id) {
        ObjectNode input = JsonNodeFactory.instance.objectNode();
        input.put("file_path", "x.txt");
        return new Message(Role.ASSISTANT, List.of(new ContentBlock.ToolUse(id, "Read", input)));
    }

    @Test
    void boundaryNeverLandsOnAssistant() {
        // 典型形态:最后一条 assistant 答复很小(装得进预算),
        // 它前面那条 user(tool_result) 极大 —— 预算在它那里超支,边界停在 assistant 上
        List<Message> messages = List.of(
                userText("第一个问题"),
                assistantToolUse("call_1"),
                userToolResult("call_1", "很大的工具输出".repeat(4000)),
                assistantText("最终答复"));

        int boundary = AutoCompactor.findBoundary(messages, 8000);

        assertTrue(boundary > 0, "有可压内容时不应返回 0");
        assertEquals(Role.USER, messages.get(boundary).role(),
                "保留段首条必须是 user,否则压缩后会话以 assistant 开头 → 每轮 400");
    }

    @Test
    void boundaryKeepsFirstMessageRoleValidWhenOnlyLastFits() {
        // 极端:只有最后一条 assistant 装得下预算
        List<Message> messages = List.of(
                userText("问题"),
                assistantText("很长很长很长的答复".repeat(50)));

        int boundary = AutoCompactor.findBoundary(messages, 20);

        assertEquals(Role.USER, messages.size() > boundary
                ? messages.get(boundary).role() : Role.USER,
                "切不出合法边界时应返回 0(调用方跳过压缩),而不是产出非法序列");
    }

    @Test
    void allUserHistoryBoundaryStaysOnUser() {
        List<Message> messages = List.of(
                userText("q1"), assistantText("a1"),
                userText("q2"), assistantText("a2"),
                userText("q3"), assistantText("a3"));

        int boundary = AutoCompactor.findBoundary(messages, 8000);

        assertEquals(Role.USER, messages.get(boundary).role());
    }

    @Test
    void historyStartingWithAssistantCannotBeRepairedByTrimming() {
        // 整条历史都以 assistant 开头(异常会话):怎么切都不合法 → 返回 0 让调用方跳过
        List<Message> messages = List.of(assistantText("孤儿开头"), userText("q"), assistantText("a"));

        assertEquals(0, AutoCompactor.findBoundary(messages, 8000),
                "切不出合法边界时宁可不压,也不能产出以 assistant 开头的会话");
    }
}
