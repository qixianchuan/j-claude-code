package dev.jclaudecode.loop;

import com.fasterxml.jackson.databind.JsonNode;
import dev.jclaudecode.llm.AssistantTurn;
import dev.jclaudecode.llm.ChatProvider;
import dev.jclaudecode.llm.TurnRequest;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;
import dev.jclaudecode.model.Role;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.tool.SettingsManager;
import dev.jclaudecode.tool.PermissionGate;
import dev.jclaudecode.tool.Tool;
import dev.jclaudecode.tool.ToolContext;
import dev.jclaudecode.tool.ToolException;
import dev.jclaudecode.tool.ToolRegistry;
import dev.jclaudecode.tool.ToolResult;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Agent loop 主循环(FR-01/02/03,ADR-001/002/003):
 * 输入 → 流式调用(带工具定义)→ tool_use → 权限门+执行 → tool_result 回填 → 循环,
 * 直到模型输出无工具调用的回复(end_turn)或达到 max_turns。
 *
 * 关键点(依据 notes/05 §2.1):
 * - 发 API 前做消息规范化:合并相邻同角色消息(API 要求 user/assistant 严格交替);
 * - 每条消息先经 Session 落盘再进入下一轮(崩溃可恢复,FR-04);
 * - 工具被拒/报错 → is_error tool_result 回给模型,让模型换策略(FR-21)。
 */
public final class AgentLoop {

    public static final int DEFAULT_MAX_TOKENS = 8192;
    public static final int DEFAULT_MAX_TURNS = 30;

    /** 一次 runOnce 的出口信息。 */
    public record TurnResult(String finalText, int toolTurns, String stopReason, String tokenStatus) {
    }

    private final ChatProvider provider;
    private final ToolRegistry tools;
    private final PermissionGate gate;
    private final Approver approver;
    private final Session session;
    private final Path cwd;
    private final String systemPrompt;
    private final int maxTokens;
    private final int maxTurns;
    private final ToolObserver observer;
    /** 压缩配置(FR-07b,notes/12):context 上限 / buffer 安全垫 / 尾段预算 / 总结输出上限。 */
    private final int contextLimit;
    private final int compactBuffer;
    private final int compactKeepTokens;
    private final int compactSummaryMaxTokens;
    private final dev.jclaudecode.tool.FileStateCache fileState = new dev.jclaudecode.tool.FileStateCache();

    public AgentLoop(
            ChatProvider provider,
            ToolRegistry tools,
            PermissionGate gate,
            Approver approver,
            Session session,
            Path cwd,
            String systemPrompt,
            int maxTokens,
            int maxTurns) {
        this(provider, tools, gate, approver, session, cwd, systemPrompt, maxTokens, maxTurns,
                ToolObserver.noop());
    }

    public AgentLoop(
            ChatProvider provider,
            ToolRegistry tools,
            PermissionGate gate,
            Approver approver,
            Session session,
            Path cwd,
            String systemPrompt,
            int maxTokens,
            int maxTurns,
            ToolObserver observer) {
        this(provider, tools, gate, approver, session, cwd, systemPrompt, maxTokens, maxTurns, observer,
                envInt("JCC_CONTEXT_LIMIT", 200_000),
                envInt("JCC_AUTO_COMPACT_BUFFER", 20_000),
                envInt("JCC_COMPACT_KEEP_TOKENS", 8_000),
                envInt("JCC_COMPACT_SUMMARY_TOKENS", 4_096));
    }

    /** 测试/内部用构造器:显式传入压缩配置,复现触发阈值。 */
    AgentLoop(
            ChatProvider provider,
            ToolRegistry tools,
            PermissionGate gate,
            Approver approver,
            Session session,
            Path cwd,
            String systemPrompt,
            int maxTokens,
            int maxTurns,
            ToolObserver observer,
            int contextLimit,
            int compactBuffer,
            int compactKeepTokens,
            int compactSummaryMaxTokens) {
        this.provider = provider;
        this.tools = tools;
        this.gate = gate;
        this.approver = approver;
        this.session = session;
        this.cwd = cwd.toAbsolutePath().normalize();
        this.systemPrompt = systemPrompt == null ? SystemPrompts.DEFAULT : systemPrompt;
        this.maxTokens = maxTokens > 0 ? maxTokens : DEFAULT_MAX_TOKENS;
        this.maxTurns = maxTurns > 0 ? maxTurns : DEFAULT_MAX_TURNS;
        this.observer = observer == null ? ToolObserver.noop() : observer;
        this.contextLimit = contextLimit;
        this.compactBuffer = compactBuffer;
        this.compactKeepTokens = compactKeepTokens;
        this.compactSummaryMaxTokens = compactSummaryMaxTokens;
    }

    /** 环境变量整数:缺失/非法时回退默认值。 */
    private static int envInt(String name, int def) {
        String v = System.getenv(name);
        if (v == null || v.isBlank()) {
            return def;
        }
        try {
            return Integer.parseInt(v.strip());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    /**
     * 处理一条用户消息直到回合结束。
     *
     * @throws IOException          模型/网络/会话落盘错误(FR-08:上层转可读提示)
     * @throws InterruptedException 用户中断(Ctrl+C,FR-02)
     */
    public TurnResult runOnce(String userText, ChatProvider.Listener listener)
            throws IOException, InterruptedException {
        session.add(Message.userText(userText));

        int toolTurns = 0;
        while (true) {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedException("用户中断");
            }
            // 先准备请求消息(可能触发压缩、改写会话),再组装 system(摘要在压缩后已就绪)
            List<Message> requestMessages = prepareRequestMessages();
            TurnRequest request = new TurnRequest(
                    resolveSystem(), requestMessages, tools.specs(), maxTokens);
            AssistantTurn turn = provider.stream(request, listener);

            Message assistantMessage = Message.assistant(turn.blocks());
            session.add(assistantMessage);

            if (!turn.wantsToolUse() || turn.toolUses().isEmpty()) {
                // token 估算显示(notes/09)
                String tokenStatus = TokenEstimator.statusText(session.messages(), contextLimit);
                String text = textOf(turn.blocks());
                return new TurnResult(text, toolTurns, turn.stopReason(), tokenStatus);
            }
            if (toolTurns >= maxTurns) {
                return new TurnResult(
                        "已达 max_turns=" + maxTurns + " 上限,本轮工具未执行。回复继续,或换个更小的任务。",
                        toolTurns, "max_turns", TokenEstimator.statusText(session.messages(), contextLimit));
            }
            toolTurns++;

            // 执行本轮的多个工具调用(FR-17/notes/31:只读工具并行,写工具串行;结果按原顺序收集)
            List<ContentBlock> resultBlocks = executeBatch(turn.toolUses());
            session.add(new Message(Role.USER, resultBlocks));
        }
    }

    /**
     * 批量执行单轮多个工具调用(FR-17 并行执行,notes/31 D1~D4):
     * - 主线程先逐条裁决权限(deny/ask 交互);ask 条目不入并行批,回退串行询问执行(D4);
     * - 只读工具 / Bash 只读命令 → 虚拟线程并发执行(D1);写工具主线程串行(副作用/mtime 竞争);
     * - 结果按 toolUses 原顺序回填(D2,与官方"id 配对"兼容);单条失败回 is_error 不中断整批(D3)。
     */
    private List<ContentBlock> executeBatch(List<ContentBlock.ToolUse> toolUses) throws InterruptedException {
        int n = toolUses.size();
        ContentBlock[] results = new ContentBlock[n];
        List<Integer> parallelIdx = new ArrayList<>();
        List<ContentBlock.ToolUse> parallelUses = new ArrayList<>();

        for (int i = 0; i < n; i++) {
            ContentBlock.ToolUse tu = toolUses.get(i);
            ContentBlock preflight = preflightTool(tu); // 未注册/deny/ask拒绝 → 直接结果;null = 可执行
            if (preflight != null) {
                results[i] = preflight;
                continue;
            }
            if (isParallelSafe(tu)) {
                parallelIdx.add(i);
                parallelUses.add(tu);
            } else {
                results[i] = invokeTool(tu); // 写工具/非安全项:主线程串行,保持顺序
            }
        }
        if (!parallelUses.isEmpty()) {
            try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
                List<java.util.concurrent.Future<ContentBlock>> futures = new ArrayList<>();
                for (ContentBlock.ToolUse tu : parallelUses) {
                    futures.add(pool.submit(() -> invokeTool(tu)));
                }
                for (int k = 0; k < parallelUses.size(); k++) {
                    try {
                        results[parallelIdx.get(k)] = futures.get(k).get();
                    } catch (java.util.concurrent.ExecutionException e) {
                        results[parallelIdx.get(k)] = ContentBlock.ToolResult.error(
                                parallelUses.get(k).id(), "工具执行出错: " + rootMessage(e));
                    }
                }
            }
        }
        List<ContentBlock> ordered = new ArrayList<>(n);
        for (ContentBlock r : results) {
            ordered.add(r);
        }
        return ordered;
    }

    /**
     * 执行前裁决(ADR-003):未注册 → 错误;deny → 错误;ask → 交互(approver),拒绝 → 错误。
     *
     * @return 直接结论(错误结果)或 null(= 通过裁决,进入 invoke)
     */
    private ContentBlock preflightTool(ContentBlock.ToolUse toolUse) {
        Tool tool = tools.get(toolUse.name());
        if (tool == null) {
            observer.onToolStart(toolUse.name(), toolUse.input());
            observer.onToolEnd(toolUse.name(), toolUse.id(), false, "未注册的工具");
            return ContentBlock.ToolResult.error(toolUse.id(), "未知工具: " + toolUse.name() + "(未注册)");
        }
        String primary = primaryValue(toolUse.name(), toolUse.input());
        PermissionGate.Verdict verdict = gate.check(toolUse.name(), primary, tool.spec().readOnly(), true);
        if (verdict == PermissionGate.Verdict.DENIED) {
            observer.onToolStart(toolUse.name(), toolUse.input());
            observer.onToolEnd(toolUse.name(), toolUse.id(), false, "命中 deny 规则");
            return ContentBlock.ToolResult.error(toolUse.id(), "权限拒绝:命中 deny 规则。");
        }
        if (verdict == PermissionGate.Verdict.ASK) {
            Approver.PermissionChoice choice = approveWithMemory(tool, toolUse.name(), primary, toolUse.input());
            if (choice == Approver.PermissionChoice.DENY) {
                observer.onToolStart(toolUse.name(), toolUse.input());
                observer.onToolEnd(toolUse.name(), toolUse.id(), false, "用户拒绝");
                return ContentBlock.ToolResult.error(toolUse.id(), "用户拒绝了该操作。请换一种不越权的方式。");
            }
        }
        return null;
    }

    /** 并行安全判定(notes/31 D1):只读工具或 Bash 只读命令 → 可并发;写工具/交互工具 → 串行。 */
    private boolean isParallelSafe(ContentBlock.ToolUse toolUse) {
        Tool tool = tools.get(toolUse.name());
        if (tool == null) {
            return false;
        }
        if (tool.spec().readOnly()) {
            return true;
        }
        // Bash 读命令按命令级判定(内置只读集,PermissionGate)
        if (toolUse.name().equals("Bash")) {
            String primary = primaryValue(toolUse.name(), toolUse.input());
            return PermissionGate.isReadOnlyCommand(primary == null ? "" : primary);
        }
        return false;
    }

    /** 执行单个工具调用(裁决已通过);工具内 ask 走 gate + approver 回调(notes/13 D5)。 */
    private ContentBlock invokeTool(ContentBlock.ToolUse toolUse) {
        Tool tool = tools.get(toolUse.name());
        observer.onToolStart(toolUse.name(), toolUse.input());
        try {
            ToolContext toolContext = new ToolContext(cwd, fileState,
                    (toolName, toolInput, reason) -> {
                        String pv = primaryValue(toolName, toolInput);
                        PermissionGate.Verdict dynamic = gate.check(toolName, pv, tool.spec().readOnly(), false);
                        if (dynamic == PermissionGate.Verdict.ALLOWED) {
                            return true;
                        }
                        if (dynamic == PermissionGate.Verdict.DENIED) {
                            return false;
                        }
                        return approver.choose(tool.spec(), toolInput) != Approver.PermissionChoice.DENY;
                    });
            ToolResult result = tool.invoke(toolContext, toolUse.input());
            observer.onToolEnd(toolUse.name(), toolUse.id(), true, preview(result.content()));
            return ContentBlock.ToolResult.ok(toolUse.id(), result.content());
        } catch (InterruptedException e) {
            // 并行批/Ctrl+C:恢复中断标记,以 is_error 回模型,不中断整批(notes/31 D3)
            Thread.currentThread().interrupt();
            observer.onToolEnd(toolUse.name(), toolUse.id(), false, "执行被中断");
            return ContentBlock.ToolResult.error(toolUse.id(), "工具执行被中断。");
        } catch (ToolException e) {
            observer.onToolEnd(toolUse.name(), toolUse.id(), false, e.getMessage());
            return ContentBlock.ToolResult.error(toolUse.id(), e.getMessage());
        } catch (IOException e) {
            observer.onToolEnd(toolUse.name(), toolUse.id(), false, e.getMessage());
            return ContentBlock.ToolResult.error(toolUse.id(), "工具执行出错: " + e.getMessage());
        }
    }

    /**
     * 请求前压缩检查(FR-07b):超过有效窗口(contextLimit - buffer)→ 先试微压缩视图(免费),
     * 仍超 → 全量 LLM 压缩。微压缩视图仅用于本次请求不落盘;全量压缩会改写会话。
     */
    private List<Message> prepareRequestMessages() throws IOException, InterruptedException {
        List<Message> messages = session.messages();
        if (!AutoCompactor.needsCompaction(messages, contextLimit, compactBuffer)) {
            return normalizeMessages(messages);
        }
        List<Message> microView = MicroCompactor.microcompact(messages);
        if (!AutoCompactor.needsCompaction(microView, contextLimit, compactBuffer)) {
            return normalizeMessages(microView); // 微压缩视图仅本次请求(notes/11 §5)
        }
        fullCompactNow(); // 全量 LLM 压缩;LLM 失败时内部跳过,继续用原消息(notes/12 §1.5)
        return normalizeMessages(session.messages());
    }

    /** 手动(/compact,FR-31)或自动触发一次全量压缩;成功返回摘要,无需压/失败返回 null。 */
    public String fullCompactNow() throws InterruptedException {
        var result = AutoCompactor.compact(session, provider, compactKeepTokens, compactSummaryMaxTokens);
        if (result.isEmpty()) {
            return null;
        }
        var r = result.get();
        observer.onCompaction(preview(r.summary()), r.preservedMessages());
        return r.summary();
    }

    /** 摘要前置 system(notes/12 §2 D5:Claude Code 权威做法);无压缩记录时原样返回。 */
    private String resolveSystem() {
        String summaryBlock = session.systemSummary();
        if (summaryBlock == null) {
            return systemPrompt;
        }
        return "以下是早期对话被压缩后的上下文摘要,供参考(详细内容已不在上下文中):\n\n"
                + summaryBlock + "\n\n------------------------------\n\n" + systemPrompt;
    }

    /** 提取 ExecutionException 根因消息(并行批中某工具抛未检查异常时,notes/31 D3)。 */
    private static String rootMessage(Throwable e) {
        Throwable cause = e;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        String message = cause.getMessage();
        return message == null || message.isBlank() ? cause.getClass().getSimpleName() : message;
    }

    /**
     * ASK 裁决 + 决策副作用(notes/13 D3/D4/D2):
     * - ALLOW_SESSION → gate 会话记忆(Tool(exact) 入内存,不落盘);
     * - ALLOW_FOREVER → 仅 Bash 写入项目设置文件并加入内存规则;其余工具降级为 ALLOW_ONE;
     * - DENY → 拒绝(以 is_error 回给模型)。
     */
    private Approver.PermissionChoice approveWithMemory(Tool tool, String toolName, String primary, com.fasterxml.jackson.databind.JsonNode input) {
        Approver.PermissionChoice choice = approver.choose(tool.spec(), input);
        if (choice == Approver.PermissionChoice.ALLOW_SESSION) {
            gate.allowForSession(ruleFor(toolName, primary));
        } else if (choice == Approver.PermissionChoice.ALLOW_FOREVER) {
            if (toolName.equals("Bash") && primary != null) {
                try {
                    SettingsManager.saveProjectAllow(cwd, ruleFor(toolName, primary));
                    gate.addAllowRule(ruleFor(toolName, primary));
                } catch (IOException e) {
                    // 落盘失败不阻塞执行:降级为本次允许
                    System.err.println("[警告] 写入永久允许规则失败,仅本次生效: " + e.getMessage());
                }
            }
            // 非 Bash(文件修改)不提供永久:降级为本次允许(官方口径 notes/04 §1)
        }
        return choice;
    }

    /** 规则形态 <Tool>(exact):primary 为空时退化为整工具匹配。 */
    private static String ruleFor(String toolName, String primary) {
        return primary == null || primary.isBlank() ? toolName : toolName + "(" + primary + ")";
    }
    private static String preview(String content) {
        if (content == null) {
            return "";
        }
        String flat = content.replace('\n', ' ').strip();
        return flat.length() <= 80 ? flat : flat.substring(0, 80) + "…";
    }

    /**
     * 消息规范化(notes/05 §2.1 的简化版):合并相邻同角色消息,
     * 保证发给 API 的消息严格 user/assistant 交替。不修改会话本身。
     */
    static List<Message> normalizeMessages(List<Message> messages) {
        List<Message> normalized = new ArrayList<>();
        for (Message message : messages) {
            if (message.content().isEmpty()) {
                continue;
            }
            if (normalized.isEmpty()) {
                normalized.add(message);
                continue;
            }
            Message last = normalized.get(normalized.size() - 1);
            if (last.role() == message.role()) {
                List<ContentBlock> merged = new ArrayList<>(last.content());
                merged.addAll(message.content());
                normalized.set(normalized.size() - 1, new Message(last.role(), merged));
            } else {
                normalized.add(message);
            }
        }
        return normalized;
    }

    /** 拼接 assistant 消息中的全部文本块(最终答复)。 */
    static String textOf(List<ContentBlock> blocks) {
        StringBuilder text = new StringBuilder();
        for (ContentBlock block : blocks) {
            if (block instanceof ContentBlock.Text t) {
                text.append(t.text());
            }
        }
        return text.toString();
    }

    /** 权限规则匹配用主值(Bash=命令;文件类=路径)。 */
    private static String primaryValue(String toolName, JsonNode input) {
        return switch (toolName) {
            case "Bash" -> input.path("command").asText(null);
            case "Read", "Write", "Edit" -> input.path("file_path").asText(null);
            case "Glob", "Grep" -> input.path("path").asText(null);
            default -> null;
        };
    }
}
