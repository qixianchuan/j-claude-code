package dev.jclaudecode.loop;

import dev.jclaudecode.TestProvider;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;
import dev.jclaudecode.model.Role;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** AutoCompactor 纯逻辑测试(notes/12:触发公式/边界选择/序列化/总结调用)。 */
class AutoCompactorTest {

    private static List<Message> messages(int count, int chars) {
        List<Message> list = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            list.add(Message.userText("u".repeat(chars) + i));
        }
        return list;
    }

    @Test
    void needsCompactionRespectsEffectiveWindow() {
        List<Message> big = messages(5, 100); // 每条 ≈25+ token
        assertTrue(AutoCompactor.needsCompaction(big, 100, 20), "约 125+ token > 有效窗口 80");
        assertFalse(AutoCompactor.needsCompaction(big, 300, 20), "≤ 有效窗口 280");
        assertFalse(AutoCompactor.needsCompaction(List.of(), 200, 20));
    }

    @Test
    void findBoundaryKeepsTailWithinBudget() {
        List<Message> msgs = messages(5, 200); // 每条 ≈50+ token
        int boundary = AutoCompactor.findBoundary(msgs, 120);
        assertTrue(boundary > 0 && boundary < msgs.size(), "边界应落在中间,实际 " + boundary);
        int tailTokens = TokenEstimator.estimate(msgs.subList(boundary, msgs.size()));
        assertTrue(tailTokens <= 120, "尾段估算 " + tailTokens + " 应 ≤ 预算 120");
    }

    @Test
    void findBoundaryKeepsToolPairTogether() {
        Message head = Message.userText("你好用户");
        Message use = Message.assistant(List.of(ContentBlock.ToolUse.withInput("t1", "Read", null)));
        Message result = new Message(Role.USER, List.of(ContentBlock.ToolResult.ok("t1", "x".repeat(5000))));
        List<Message> msgs = List.of(head, use, result);

        int boundary = AutoCompactor.findBoundary(msgs, 10);
        assertEquals(1, boundary, "tool_use + tool_result 应整对保留在尾段");
    }

    @Test
    void findBoundaryZeroWhenBudgetCoversAll() {
        assertEquals(0, AutoCompactor.findBoundary(messages(3, 40), 10000));
    }

    @Test
    void serializeUsesPrefixesAndTruncatesToolResults() {
        String big = "x".repeat(3000);
        Message user = new Message(Role.USER, List.of(ContentBlock.ToolResult.ok("t1", big)));
        String s = AutoCompactor.serializeMessage(user);
        assertTrue(s.startsWith("[Tool result]: "));
        assertTrue(s.contains("[truncated]"), "超长工具输出应截断标注");
        assertTrue(s.length() < 3000);

        Message asst = Message.assistant(List.of(
                new ContentBlock.Text("hi"),
                ContentBlock.ToolUse.withInput("t2", "Bash", null)));
        String s2 = AutoCompactor.serializeMessage(asst);
        assertTrue(s2.contains("[Assistant]: hi"));
        assertTrue(s2.contains("[Assistant tool call]: Bash("));
    }

    @Test
    void buildPromptEmbedsConversationAndPriorSummary() {
        String p1 = AutoCompactor.buildSummaryPrompt("对话内容", null);
        assertTrue(p1.contains("<conversation>"));
        assertTrue(p1.contains("## Objective"), "应包含五段式模板");
        String p2 = AutoCompactor.buildSummaryPrompt("新对话", "旧摘要");
        assertTrue(p2.contains("<prior-summary>"));
        assertTrue(p2.contains("<conversation>"));
    }

    @Test
    void summarizeReturnsProviderText() throws Exception {
        TestProvider provider = new TestProvider(false);
        String result = AutoCompactor.summarize(provider, "prompt", 4096);
        assertEquals(provider.summaryReply, result);
        assertEquals(1, provider.summaryCalls);
    }

    @Test
    void summarizePropagatesIOException() {
        TestProvider provider = new TestProvider(true);
        assertThrows(IOException.class, () -> AutoCompactor.summarize(provider, "prompt", 4096));
    }
}