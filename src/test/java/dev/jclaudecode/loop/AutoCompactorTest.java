package dev.jclaudecode.loop;

import dev.jclaudecode.TestProvider;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;
import dev.jclaudecode.model.Role;
import dev.jclaudecode.session.Session;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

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
    void chineseLongSessionTriggersCompaction() {
        // round 32/notes/34 D5 验收:中文长会话应能触发压缩(旧实现低估 3~6 倍,
        // 中文会话永远不触发、贴满窗口才压缩甚至溢出上下文,已修复)。
        // 1000 中文字符按 ~1.2 字符/token ≈ 833 token;有效窗口 = 600-40 = 560,
        // 新估算 833 > 560 触发;旧估算(字符/4 ≈ 250+JSON 壳)会误判为不触发。
        List<Message> chinese = List.of(Message.userText("中".repeat(1000)));
        assertTrue(AutoCompactor.needsCompaction(chinese, 600, 40),
                "中文长会话在新估算下应触发压缩(修复前低估而不触发)");
        // 同量英文:1000 ASCII 字符 ≈ 250 token < 560,不触发 —— 英文不受影响(notes/34 D3)
        List<Message> ascii = List.of(Message.userText("a".repeat(1000)));
        assertFalse(AutoCompactor.needsCompaction(ascii, 600, 40),
                "等量英文不触发,码点分类不误伤英文会话");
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

        // round 489 语义变更(非为变绿而改):旧期望是 1,即保留段 = [assistant(tool_use),
        // user(tool_result)]。但压缩后这段就是整个会话,而 Anthropic 要求<b>首条必须是 user</b>
        // ——那样切会以 assistant 开头,之后每轮 400 且不可恢复。
        // 本形态下任何"保留尾段"的切法都不合法:起点放 1 则首条是 assistant;
        // 放 2 则留下没有 tool_use 的孤儿 tool_result。故返回 0 = 跳过本次压缩。
        assertEquals(0, AutoCompactor.findBoundary(msgs, 10),
                "切不出合法边界时应跳过压缩,而不是产出以 assistant 开头的会话");
    }

    @Test
    void findBoundaryStartsOnUserWhenTailHasRoomAfterToolPair() {
        // 反向断言:当工具对之后还有内容时,压缩仍应发生,且边界落在 user 上
        Message head = Message.userText("你好用户");
        Message use = Message.assistant(List.of(ContentBlock.ToolUse.withInput("t1", "Read", null)));
        Message result = new Message(Role.USER, List.of(ContentBlock.ToolResult.ok("t1", "x".repeat(5000))));
        Message next = Message.userText("下一个问题");
        Message answer = Message.assistant(List.of(new ContentBlock.Text("答复")));
        List<Message> msgs = List.of(head, use, result, next, answer);

        int boundary = AutoCompactor.findBoundary(msgs, 10);

        assertTrue(boundary > 0, "有可压内容时不应返回 0");
        assertEquals(Role.USER, msgs.get(boundary).role(),
                "保留段首条必须是 user(压缩后它就是会话首条)");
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

    // ---- 边界补充用例 ----

    @Test
    void findBoundaryOnEmptyHistory() {
        assertEquals(0, AutoCompactor.findBoundary(List.of(), 8000), "空历史无边界可言");
        assertEquals(0, AutoCompactor.findBoundary(List.of(), 0), "空历史 + 零预算同样返回 0");
    }

    @Test
    void findBoundaryOnSingleMessage() {
        // 只有一条消息时无论预算大小都返回 0:
        // 预算够 → 吞下后 boundary=0;预算不够 → break 后 boundary=1,
        // 但"至少保留最近一条"把它拉回 size-1=0。两种情况都无旧段可总结。
        List<Message> one = messages(1, 200);
        assertEquals(0, AutoCompactor.findBoundary(one, 1), "预算极小也返回 0(至少保留最近一条)");
        assertEquals(0, AutoCompactor.findBoundary(one, 1_000_000), "预算充裕同样返回 0");
    }

    @Test
    void needsCompactionAtThresholdBoundary() {
        List<Message> msgs = messages(3, 100);
        int tokens = TokenEstimator.estimate(msgs);
        int buffer = 20;
        // 判定式是严格大于:estimate(messages) > contextLimit - buffer,
        // 所以"刚好等于有效窗口"不算超限(边界为开区间),多 1 个 token 才触发。
        assertFalse(AutoCompactor.needsCompaction(msgs, tokens + buffer, buffer),
                "estimate 恰等于有效窗口时不压缩(严格 >)");
        assertTrue(AutoCompactor.needsCompaction(msgs, tokens + buffer - 1, buffer),
                "超出有效窗口 1 token 即触发压缩");
    }

    @Test
    void compactReturnsEmptyWhenSummaryIsBlank(@TempDir Path dir) throws Exception {
        TestProvider provider = new TestProvider(false);
        provider.summaryReply = "   \n  "; // 空白摘要:等价于没有摘要,应跳过压缩

        Session session = Session.open(dir.resolve("s.jsonl"));
        for (int i = 0; i < 5; i++) {
            session.add(Message.userText("早期历史消息,内容较长,用来抬高 token 估算。" + "x".repeat(200) + i));
        }

        Optional<AutoCompactor.FullCompactionResult> result =
                AutoCompactor.compact(session, provider, 50, 4096);

        assertTrue(result.isEmpty(), "摘要为空白应返回 empty(notes/12 §1.5 不可行则跳过)");
        assertEquals(1, provider.summaryCalls, "总结模型确实被调用了一次");
        assertEquals(0, session.compactions().size(), "不应写入压缩点");
        assertEquals(5, session.messages().size(), "会话保持原样,不丢消息");
    }

    @Test
    void compactCarriesExtraInstructionIntoSummaryPrompt(@TempDir Path dir) throws Exception {
        TestProvider provider = new TestProvider(false);
        Session session = Session.open(dir.resolve("s.jsonl"));
        for (int i = 0; i < 5; i++) {
            session.add(Message.userText("早期历史消息,内容较长,用来抬高 token 估算。" + "x".repeat(200) + i));
        }

        var result = AutoCompactor.compact(session, provider, 50, 4096, "保留所有 API 契约细节");

        assertTrue(result.isPresent(), "有可压缩内容时应压缩成功");
        StringBuilder promptText = new StringBuilder();
        provider.lastSummaryRequest.messages().forEach(m -> m.content().forEach(b -> {
            if (b instanceof dev.jclaudecode.model.ContentBlock.Text t) {
                promptText.append(t.text()).append('\n');
            }
        }));
        assertTrue(promptText.toString().contains("保留所有 API 契约细节"),
                "自定义指示必须进摘要 prompt:" + promptText);
    }

    @Test
    void compactWithoutInstructionKeepsPromptShape(@TempDir Path dir) throws Exception {
        // 反向断言:不传指示时,摘要 prompt 里不该出现"额外要求"这段(否则等于默认改了行为)
        TestProvider provider = new TestProvider(false);
        Session session = Session.open(dir.resolve("s2.jsonl"));
        for (int i = 0; i < 5; i++) {
            session.add(Message.userText("早期历史消息,内容较长,用来抬高 token 估算。" + "y".repeat(200) + i));
        }

        AutoCompactor.compact(session, provider, 50, 4096);

        StringBuilder promptText = new StringBuilder();
        provider.lastSummaryRequest.messages().forEach(m -> m.content().forEach(b -> {
            if (b instanceof dev.jclaudecode.model.ContentBlock.Text t) {
                promptText.append(t.text()).append('\n');
            }
        }));
        assertTrue(promptText.toString().contains("创建一份新摘要"), "基本摘要模板仍在");
        assertFalse(promptText.toString().contains("额外要求"),
                "无指示时不得出现额外要求段:" + promptText);
    }
}