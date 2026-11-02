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
 * 全量摘要压缩(FR-07b):把"早期对话"换成一段结构化摘要,只保留最近尾段原样消息。
 *
 * <p><b>与 {@link MicroCompactor} 的分工</b>:两者都由 {@code AgentLoop} 在发请求前触发,但代价与效果不同 ——
 * <ul>
 *   <li>{@link MicroCompactor}:零成本、无 LLM 调用,只是把旧 tool_result 的内容换成占位符。
 *       先试它;够用就不往下走,且结果<b>只用于本次请求</b>,不改写会话;</li>
 *   <li>本类:需要一次额外的 LLM 总结调用(收费、有延迟、可能失败),但能把大量历史压成
 *       一段可接续的交接文档,并<b>真正改写会话</b>。只在微压缩视图仍超出窗口时才启用。</li>
 * </ul>
 * 触发时机统一由 {@link #needsCompaction} 判定:{@code estimate(messages) > contextLimit - buffer}。
 *
 * <p><b>必须保证的 API 不变量</b>:assistant 消息里的每个 {@code tool_use} 必须紧随其配对的
 * {@code tool_result}(中间不能插入别的内容,更不能拆到不同的保留/丢弃段)。
 * Anthropic 对配对被打断的请求直接返回 400,所以选边界时一旦检测到
 * {@code tool_use}/{@code tool_result} 被切开,必须把边界前移(见 {@link #findBoundary})。
 *
 * <p>流程:估算超阈值 → 尾部贪心选边界 → 旧段序列化瘦身 → LLM 总结({@code tools=[]},
 * maxTokens ≤ 4096)→ {@code session.compact(摘要 + 保留尾段)}。
 * 任一步不可行即返回 {@link java.util.Optional#empty()},让循环继续而不是崩掉(notes/03 共同本质 #5)。
 *
 * <p>算法学习自 notes/12(opencode V2 compaction.ts:尾部按条贪心选边界 / 序列化瘦身 /
 * 总结时不给工具 / 失败跳过)+ Claude Code "摘要前置 system" 的权威口径(notes/11 §4)。
 */
public final class AutoCompactor {

    /** 喂给总结模型的工具输出截断线(notes/12 §1.1 TOOL_OUTPUT_MAX_CHARS)。 */
    static final int TOOL_OUTPUT_MAX_CHARS = 2000;

    private AutoCompactor() {
    }

    /**
     * 压缩是否必要:估算 token 数超过有效窗口 {@code contextLimit - buffer} 即需要压缩。
     *
     * <p>减去的 buffer 是给下一轮模型输出留的安全垫 —— 不能等真正贴着窗口上限才压,
     * 那时一次工具输出就可能把请求顶爆(notes/12 §1.6 compactIfNeeded)。
     *
     * @param messages     待估算的消息列表(通常传会话全量消息或微压缩后的视图)
     * @param contextLimit 上下文窗口总容量(典型值 200_000)
     * @param buffer       安全垫 token(典型值 20_000)
     * @return true = 估算值已超过 {@code contextLimit - buffer},需要压缩
     */
    public static boolean needsCompaction(List<Message> messages, int contextLimit, int buffer) {
        return TokenEstimator.estimate(messages) > (contextLimit - buffer);
    }

    /**
     * 找压缩边界(notes/12 §1.3 select):从最新往回按条累加 keepTokens 预算,
     * 预算吞不下的一条定为其前一条为边界;并保证不拆开 tool_use/tool_result 对。
     * 至少保留最近 1 条。
     *
     * <p>为什么"往回累加"而不是从头部切固定比例:对话尾部才是模型下一步最需要的上下文,
     * 保留段必须由"最近"定义,头部的量随历史增长自然被压掉,无需额外启发式。
     *
     * @param messages   会话全量消息
     * @param keepTokens 保留尾段的 token 预算(默认 8000)
     * @return 保留尾段的起始下标;尾段为 {@code messages[boundary, size)},
     *         <b>其首条保证是 {@link Role#USER}</b>(压缩后它就是会话首条,
     *         Anthropic 要求首条必须是 user)。
     *         返回 0 表示无需压缩(预算已覆盖全部消息,或切不出合法边界 ——
     *         调用方两种都按"跳过"处理)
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
        // 保留段必须同时满足两个约束,且必须"一起"满足 —— 不能先修一个再修另一个各跑一遍。
        //
        // 约束①(审查 §2.5,round 489):首条必须是 USER。压缩后 Session 里剩下的就是 preserved
        //   这一段,而 Anthropic 要求会话首条是 user。边界天然可能落在 assistant 上:预算从尾部
        //   向前累加,最后一条 assistant 答复通常很小、装得进预算,而它前面那条巨大的
        //   user(tool_result) 一超出预算,边界就停在 assistant 上 → 之后每轮 400 且不可恢复。
        // 约束②(审查 §1.1,round 507):不拆开 tool_use/tool_result 对。若保留段第一条(USER)含
        //   tool_result,而它前面的 assistant 正是发出该 tool_use 的那条,则这一对被切开 ——
        //   旧的 tool_use 被总结掉、tool_result 却留在上下文里,请求同样 400。
        //
        // 为什么必须合并:修①的动作是把边界从 assistant 前移到它前面那条 user,而那条 user
        //   通常正是 tool_result 的载体 —— 于是修①**重新切开**了②刚修好的一对(旧实现先跑②再跑①,
        //   ①之后不再复查②,就会产出"保留段以孤儿 tool_result 开头"的非法序列)。
        // 所以只要任一约束不满足就继续前移,直到两者同时成立(或退到 0 = 跳过压缩)。
        while (boundary > 0
                && (messages.get(boundary).role() != Role.USER
                        || isToolPairSplit(messages, boundary))) {
            boundary--;
        }
        if (boundary == 0 && messages.get(0).role() != Role.USER) {
            // 整条历史都以 assistant 开头(异常会话),怎么切都切不出合法序列。
            // 返回 0 = 交给调用方跳过本次压缩:宁可不压,也不能产出非法消息序列。
            return 0;
        }
        return boundary;
    }

    /**
     * 判断给定边界是否把一对 tool_use / tool_result 切开了。
     *
     * @param messages 会话全量消息
     * @param boundary 候选边界:保留段从该下标开始
     * @return true = 保留段首条是 tool_result 且配对的 tool_use 落在被丢弃段,需要回退边界
     */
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

    /**
     * 序列化一条消息为扁平文本(notes/12 §1.2 serialize:角色前缀 + 截断)。
     *
     * @param message 待序列化的消息
     * @return 该消息的纯文本表示;空消息返回空串
     */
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
            } else if (block instanceof ContentBlock.Image img) {
                // 图片只留一行说明:base64 灌进摘要 prompt 既烧钱又挤掉真正要总结的内容
                if (!sb.isEmpty()) sb.append("\n");
                sb.append("[User image]: ").append(img.sourcePath() == null ? "(附件)" : img.sourcePath());
            }
        }
        return sb.toString();
    }

    /**
     * 截断超长工具输出后再喂给总结模型(notes/12 §1.1 TOOL_OUTPUT_MAX_CHARS)。
     *
     * <p>单条工具输出可能几万字符,而它对摘要的价值往往只在开头几行;不截断会把总结请求
     * 本身顶爆,等于用一次超限失败换来压缩失败。
     *
     * @param value 原文;可为 null
     * @return 不超过 {@link #TOOL_OUTPUT_MAX_CHARS} 的文本,超长时追加 {@code [truncated]} 标记
     */
    static String truncate(String value) {
        if (value == null) {
            return "";
        }
        // R546：走 safeCut —— 截断后的文本会作为摘要输入发给模型，勈开代理对会产出
        // 不可编码的孤立高位代理（与 B 批 TruncateService 收口同口径）。
        return value.length() <= TOOL_OUTPUT_MAX_CHARS ? value
                : dev.jclaudecode.tool.TruncateService.safeCut(value, TOOL_OUTPUT_MAX_CHARS) + "\n[truncated]";
    }

    /**
     * 把要总结的旧段序列化成一份扁平对话文本(notes/12 §1.4 conversation)。
     *
     * <p>为什么不用原始 JSON:总结模型只需要看懂"谁说了什么",JSON 里的结构噪声
     * (嵌套 content 数组、id 字段)会白白吃掉 token 预算,故压成带角色前缀的纯文本。
     *
     * @param head 待丢弃(即待总结)的消息段,通常是 {@code messages[0, boundary)}
     * @return 以空行分隔的对话文本;全部消息都为空内容时返回空串
     */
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
     * 组装总结 prompt(notes/12 §1.4 buildPrompt):无旧摘要时直接建新;
     * 有旧摘要时走合并更新指令 —— 旧摘要会被丢弃,所以必须显式要求"冲突时以新对话为准",
     * 否则模型可能把已完成的旧状态重新带回摘要。
     *
     * @param conversation    旧段序列化后的对话文本
     * @param previousSummary 上一轮压缩留下的摘要;null 或空白表示首次压缩
     * @return 交给总结模型的完整 prompt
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

    /**
     * 一次全量压缩的结果。
     *
     * @param summary           新生成的摘要文本(已写入会话,会作为后续请求的 system 前置块)
     * @param preservedMessages 压缩后原样保留的最近消息条数;可用于向用户报告"清掉了多少"
     */
    public record FullCompactionResult(String summary, int preservedMessages) {
    }

    /**
     * 执行一次全量压缩(选边界 → 序列化 → LLM 总结 → {@code session.compact})。
     *
     * <p>设计取舍:宁可压缩失败也不让主流程崩。LLM 调用失败、摘要为空、边界无意义、
     * 会话落盘失败,一律返回 {@link java.util.Optional#empty()} 让调用方优雅跳过(notes/12 §1.5)。
     * 唯一的例外是用户中断:{@code InterruptedException} 直接上抛,不做吞异常处理。
     *
     * @param session          会话:既提供待压缩消息,也接收压缩结果
     * @param provider         用于生成摘要的模型供应商;会被以"无工具、单条 user 消息"的方式调用
     * @param keepTokens       保留尾段的 token 预算,见 {@link #findBoundary}
     * @param summaryMaxTokens 总结输出的 token 上限
     * @return 压缩成功时返回摘要与保留条数;无需压缩或任一步失败时返回 empty
     * @throws InterruptedException 总结模型调用期间线程被中断
     */
    public static Optional<FullCompactionResult> compact(
            Session session, ChatProvider provider, int keepTokens, int summaryMaxTokens)
            throws InterruptedException {
        return compact(session, provider, keepTokens, summaryMaxTokens, null);
    }

    /**
     * 带自定义指示的全量压缩(notes/383,阶段十一 G71)。
     *
     * <p>用户可以在压缩时提要求("保留所有 API 契约细节""把未完成 TODO 列全"),
     * 指示会被追加到摘要 prompt 末尾——刻意做成"追加"而不是"替换模板":
     * 压缩产物要继续当 system 前置段使用,格式约束不能被用户随手写的一句话破坏。
     *
     * @param extraInstruction 额外要求;null/空白表示无(行为与旧版逐字一致)
     */
    public static Optional<FullCompactionResult> compact(
            Session session, ChatProvider provider, int keepTokens, int summaryMaxTokens,
            String extraInstruction)
            throws InterruptedException {
        List<Message> messages = session.messages();
        int boundary = findBoundary(messages, keepTokens);
        if (boundary <= 0) {
            // 审查 §2.11(round 490):0 有两种含义 —— ①预算覆盖了全部消息(没得压,正常);
            // ②切不出合法边界(整段是一个巨大的工具对,或历史以 assistant 开头)。
            // 前者的静默返回是对的;后者意味着"已经超限却压不动",必须让人看见,
            // 否则现象是上下文溢出 400,而根因藏在这里。
            if (TokenEstimator.estimate(messages) > keepTokens) {
                System.err.println("[警告] 会话已超过压缩预算,但切不出合法的压缩边界"
                        + "(整段可能是单个超大的工具调用对),本次跳过全量压缩。"
                        + "可 /compact 手动触发,或用 /clear 开新会话。");
            }
            return Optional.empty();
        }
        String head = serializeHead(messages.subList(0, boundary));
        if (head.isBlank()) {
            return Optional.empty();
        }
        String prompt = buildSummaryPrompt(head, session.systemSummary());
        if (extraInstruction != null && !extraInstruction.isBlank()) {
            prompt = prompt + "\n\n用户本次压缩的额外要求(在不破坏上述摘要格式的前提下优先满足):\n"
                    + extraInstruction.strip();
        }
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

    /**
     * 调用总结模型生成摘要:不传 system、不给工具、只发一条 user 消息,流式读完取全部文本。
     *
     * <p>不给工具是刻意的:总结是一次"内部调用",若给它工具定义,模型可能试图调用工具而不是
     * 直接产出摘要,既浪费轮次也污染结果(notes/12 §1.5)。
     *
     * @param provider  模型供应商
     * @param prompt    由 {@link #buildSummaryPrompt} 组装的总结指令
     * @param maxTokens 摘要输出上限
     * @return 去掉首尾空白的摘要文本
     * @throws IOException          网络/协议错误,由 {@link #compact} 转成 empty
     * @throws InterruptedException 调用被中断
     */
    static String summarize(ChatProvider provider, String prompt, int maxTokens)
            throws IOException, InterruptedException {
        TurnRequest request = new TurnRequest(null, List.of(Message.userText(prompt)), List.of(), maxTokens);
        AssistantTurn turn = provider.stream(request, delta -> {
            // 总结调用的流式增量无需展示
        });
        return AgentLoop.textOf(turn.blocks()).strip();
    }
}