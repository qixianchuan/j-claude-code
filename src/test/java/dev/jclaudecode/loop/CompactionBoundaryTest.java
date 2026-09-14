package dev.jclaudecode.loop;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;
import dev.jclaudecode.model.Role;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
    void pathologicalToolPairSkipsCompactionInsteadOfOrphaning() {
        // 典型形态:最后一条 assistant 答复很小(装得进预算),它前面那条 user(tool_result) 极大
        // —— 唯一装得进预算的边界落在 assistant 上;回退到 user 又正好切在 tool_result 上
        // (它的 tool_use 会被丢进被压缩段)。
        // 修正前:先修工具对、再回退到 user,第二次回退不再复查 → 保留段以孤儿 tool_result 开头,
        // 之后每轮 400 且不可恢复(审查 §1.1,round 507)。
        // 正确行为:任何 >0 的边界都不合法 → 返回 0 = 跳过本次压缩。
        List<Message> messages = List.of(
                userText("第一个问题"),
                assistantToolUse("call_1"),
                userToolResult("call_1", "很大的工具输出".repeat(4000)),
                assistantText("最终答复"));

        int boundary = AutoCompactor.findBoundary(messages, 8000);

        assertEquals(0, boundary,
                "任何 >0 的边界都会切开 call_1 这一对(首条 assistant 或孤儿 tool_result)→ 必须跳过压缩");
    }

    @Test
    void boundaryPreservesWholeToolPairWhenPossible() {
        // 反向断言:当工具对之后还有可保留内容时,压缩仍应发生,且整对 tool_use/tool_result
        // 必须完整落在保留段内(不得以孤儿 tool_result 开头)。
        List<Message> messages = List.of(
                userText("旧问题"),
                assistantText("旧答复"),
                userText("新问题".repeat(4000)),   // 巨大 → 边界停在其后
                assistantToolUse("call_2"),
                userToolResult("call_2", "小结果"),
                assistantText("最终答复"));

        int boundary = AutoCompactor.findBoundary(messages, 8000);

        assertTrue(boundary > 0, "存在合法边界时不应跳过压缩");
        assertEquals(Role.USER, messages.get(boundary).role(),
                "保留段首条必须是 user(压缩后它就是会话首条)");
        assertFalse(hasOrphanToolResult(messages, boundary),
                "保留段不得含配对 tool_use 落在被丢弃段的孤儿 tool_result");
    }

    /**
     * 保留段 {@code [boundary, size)} 是否含孤儿 tool_result(其配对 tool_use 落在被丢弃段)。
     *
     * <p>这是压缩产物合法性的核心不变量:Anthropic/OpenAI 都要求 tool_result 必有配对的
     * tool_use,否则整轮请求 400 且不重试(会话不可恢复)。
     */
    private static boolean hasOrphanToolResult(List<Message> messages, int boundary) {
        int from = Math.max(0, boundary);
        for (int i = from; i < messages.size(); i++) {
            for (ContentBlock block : messages.get(i).content()) {
                if (!(block instanceof ContentBlock.ToolResult result)) {
                    continue;
                }
                boolean useKept = false;
                for (int j = from; j < messages.size() && !useKept; j++) {
                    for (ContentBlock u : messages.get(j).content()) {
                        if (u instanceof ContentBlock.ToolUse use && use.id().equals(result.toolUseId())) {
                            useKept = true;
                            break;
                        }
                    }
                }
                if (!useKept) {
                    return true;
                }
            }
        }
        return false;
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
