package dev.jclaudecode.loop;

import dev.jclaudecode.llm.AssistantTurn;
import dev.jclaudecode.llm.ChatProvider;
import dev.jclaudecode.llm.TurnRequest;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;
import dev.jclaudecode.model.Role;
import dev.jclaudecode.session.Session;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 完整摘要压缩(FR-07b,v0.2)。
 *
 * 学习依据:notes/12 —— opencode V2 compaction.ts 关键算法
 * (尾部按条贪心选边界 / 序列化瘦身 / LLM 总结 tools=[] / 失败跳过)+
 * Claude Code "摘要前置 system" 权威口径(notes/11 §4)。
 *
 * 流程:estimate(session) 超阈值 → 微压缩视图(免费,见 AgentLoop)仍超 →
 * 尾部贪心找边界 → head 序列化瘦身 → LLM 总结(tools=[],maxTokens≤4096)→
 * session.compact(摘要 + 保留尾段)。任一步不可行 → 返回 Optional.empty,循环继续(notes/03 共同本质 #5)。
 */
public final class AutoCompactor {

    /** 喂给总结模型的工具输出截断线(notes/12 §1.1 TOOL_OUTPUT_MAX_CHARS)。 */
    static final int TOOL_OUTPUT_MAX_CHARS = 2000;

    private AutoCompactor() {
    }

    /** 压缩是否必要:estimate(messages) > contextLimit - buffer(notes/12 §1.6 compactIfNeeded)。 */
    public static boolean needsCompaction(List<Message> messages, int contextLimit, int buffer) {
        return TokenEstimator.estimate(messages) > (contextLimit - buffer);
    }

    /**
     * 找压缩边界(notes/12 §1.3 select):从最新往回按条累加 keepTokens 预算,
     * 预算吞不下的一条定为其前一条为边界;并保证不拆开 tool_use/tool_result 对。
     * 至少保留最近 1 条。
     *
     * @param keepTokens 保留尾段的 token 预算(默认 8000)
     * @return 保留尾段的起始下标;0 表示预算能覆盖全部(没得压)
     */
    public static int findBoundary(List<Message> messages, int keepTokens) {
        if (messages.isEmpty()) {
            return 0;
        }
        int boundary = messages.size();
        long budget = 0;
        for (int i = messages.size() - 1; i >= 0; i--) {
            long cost = TokenEstimator.estimateMessage(messages.get(i));
            if (budget + cost > keepTokens) {
                break;
            }
            budget += cost;
            boundary = i;
        }
        if (boundary == 0) {
            return 0;
        }
        if (boundary > messages.size() - 1) {
            boundary = messages.size() - 1; // 至少保留最近一条
        }
        // 不拆工具对:保留段第一条若是 tool_result,且它前面的 assistant 消息含对应 tool_use,
        // 则把边界前移,让整对留在保留段。
        while (boundary > 0 && isToolPairSplit(messages, boundary)) {
            boundary--;
        }
        return boundary;
    }

    private static boolean isToolPairSplit(List<Message> messages, int boundary) {
        Message first = messages.get(boundary);
        if (first.role() != Role.USER) {
            return false;
        }
        List<String> resultIds = first.content().stream()
                .filter(b -> b instanceof ContentBlock.ToolResult)
                .map(b -> ((ContentBlock.ToolResult) b).toolUseId())
                .toList();
        if (resultIds.isEmpty() || boundary - 1 < 0) {
            return false;
        }
        Message prev = messages.get(boundary - 1);
        if (prev.role() != Role.ASSISTANT) {
            return false;
        }
        List<String> useIds = prev.content().stream()
                .filter(b -> b instanceof ContentBlock.ToolUse)
                .map(b -> ((ContentBlock.ToolUse) b).id())
                .toList();
        return resultIds.stream().anyMatch(useIds::contains);
    }

    /** 序列化一条消息为扁平文本(notes/12 §1.2 serialize:角色前缀 + 截断)。 */
    static String serializeMessage(Message message) {
        StringBuilder sb = new StringBuilder();
        for (ContentBlock block : message.content()) {
            if (block instanceof ContentBlock.Text t) {
                if (!sb.isEmpty()) sb.append("\n");
                sb.append(message.role() == Role.USER ? "[User]: " : "[Assistant]: ").append(t.text());
            } else if (block instanceof ContentBlock.Thinking th && !th.thinking().isBlank()) {
                if (!sb.isEmpty()) sb.append("\n");
                sb.append("[Assistant thinking]: ").append(th.thinking());
            } else if (block instanceof ContentBlock.ToolUse tu) {
                if (!sb.isEmpty()) sb.append("\n");
                sb.append("[Assistant tool call]: ").append(tu.name())
                        .append("(").append(tu.input().toString()).append(")");
            } else if (block instanceof ContentBlock.ToolResult tr) {
                if (!sb.isEmpty()) sb.append("\n");
                sb.append("[Tool result]: ").append(truncate(tr.content()));
            }
        }
        return sb.toString();
    }

    static String truncate(String value) {
        if (value == null) {
            return "";
        }
        return value.length() <= TOOL_OUTPUT_MAX_CHARS ? value : value.substring(0, TOOL_OUTPUT_MAX_CHARS) + "\n[truncated]";
    }

    /** 把要总结的旧段序列化成一份对话文本(notes/12 §1.4:conversation)。 */
    static String serializeHead(List<Message> head) {
        List<String> parts = new ArrayList<>();
        for (Message message : head) {
            String s = serializeMessage(message);
            if (!s.isBlank()) {
                parts.add(s);
            }
        }
        return String.join("\n\n", parts);
    }

    /**
     * 组装总结 prompt(notes/12 §1.4 buildPrompt):无旧摘要直接建新;
     * 有旧摘要走合并更新指令(冲突 conversation 赢)。
     */
    static String buildSummaryPrompt(String conversation, String previousSummary) {
        String conversationBlock = "这是目前的对话内容:\n\n<conversation>\n" + conversation + "\n</conversation>";
        if (previousSummary == null || previousSummary.isBlank()) {
            return conversationBlock
                    + "\n\n请基于上面 <conversation> 中的对话历史,创建一份新摘要,让另一个编程 agent 能接着干活。\n\n"
                    + SystemPrompts.SUMMARY_TEMPLATE;
        }
        return conversationBlock
                + "\n\n这是 <conversation> 之前那段对话的摘要:\n\n<prior-summary>\n" + previousSummary + "\n</prior-summary>"
                + "\n\n请结合两者构造一份新的汇总摘要。<prior-summary> 随后会被丢弃,未带入新摘要的信息都会丢失。"
                + "\n合并规则:<conversation> 比 <prior-summary> 新,两者冲突时以 <conversation> 为准;"
                + "把 <prior-summary> 中仍相关的目标/约束/决策继续保留;已完成的工作从 Active 移到 Completed;"
                + "已解决的阻塞不再记为 Blocked。\n\n"
                + SystemPrompts.SUMMARY_TEMPLATE;
    }

    /** 一次全量压缩的结果。 */
    public record FullCompactionResult(String summary, int preservedMessages) {
    }

    /**
     * 执行一次全量压缩(边界 → 序列化 → LLM 总结 → session.compact)。
     * LLM 失败/空摘要/边界无意义 → Optional.empty,调用方应优雅跳过(notes/12 §1.5)。
     * 网络等 IOException 在此被吞掉并转 Optional.empty;InterruptedException 上抛(尊重用户中断)。
     */
    public static Optional<FullCompactionResult> compact(
            Session session, ChatProvider provider, int keepTokens, int summaryMaxTokens)
            throws InterruptedException {
        List<Message> messages = session.messages();
        int boundary = findBoundary(messages, keepTokens);
        if (boundary <= 0) {
            return Optional.empty();
        }
        String head = serializeHead(messages.subList(0, boundary));
        if (head.isBlank()) {
            return Optional.empty();
        }
        String prompt = buildSummaryPrompt(head, session.systemSummary());
        String summary;
        try {
            summary = summarize(provider, prompt, summaryMaxTokens);
        } catch (IOException e) {
            return Optional.empty(); // 网络/API 错误:跳过本次压缩,不崩
        }
        if (summary == null || summary.isBlank()) {
            return Optional.empty();
        }
        List<Message> preserved = new ArrayList<>(messages.subList(boundary, messages.size()));
        try {
            session.compact(preserved, summary);
        } catch (IOException e) {
            return Optional.empty(); // 落盘失败:跳过,保留原会话
        }
        return Optional.of(new FullCompactionResult(summary, preserved.size()));
    }

    /** 调用总结模型:不给工具、单条 user 消息、流式后取全部文本(notes/12 §1.5)。 */
    static String summarize(ChatProvider provider, String prompt, int maxTokens)
            throws IOException, InterruptedException {
        TurnRequest request = new TurnRequest(null, List.of(Message.userText(prompt)), List.of(), maxTokens);
        AssistantTurn turn = provider.stream(request, delta -> {
            // 总结调用的流式增量无需展示
        });
        return AgentLoop.textOf(turn.blocks()).strip();
    }
}