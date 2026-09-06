package dev.jclaudecode.loop;

import com.fasterxml.jackson.databind.JsonNode;
import dev.jclaudecode.llm.AssistantTurn;
import dev.jclaudecode.llm.ChatProvider;
import dev.jclaudecode.llm.TurnRequest;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;
import dev.jclaudecode.model.Role;
import dev.jclaudecode.session.Session;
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
            TurnRequest request = new TurnRequest(
                    systemPrompt, normalizeMessages(session.messages()), tools.specs(), maxTokens);
            AssistantTurn turn = provider.stream(request, listener);

            Message assistantMessage = Message.assistant(turn.blocks());
            session.add(assistantMessage);

            if (!turn.wantsToolUse() || turn.toolUses().isEmpty()) {
                // 微压缩:清空旧工具结果,腾出空间(notes/11)
                List<Message> compacted = MicroCompactor.microcompact(session.messages());
                // token 估算显示(notes/09)
                String tokenStatus = TokenEstimator.statusText(session.messages(), 200000);
                String text = textOf(turn.blocks());
                return new TurnResult(text, toolTurns, turn.stopReason(), tokenStatus);
            }
            if (toolTurns >= maxTurns) {
                return new TurnResult(
                        "已达 max_turns=" + maxTurns + " 上限,本轮工具未执行。回复继续,或换个更小的任务。",
                        toolTurns, "max_turns", TokenEstimator.statusText(session.messages(), 200000));
            }
            toolTurns++;

            // 执行本轮的多个工具调用(结果收集后作为一条 user 消息喂回)
            List<ContentBlock> resultBlocks = new ArrayList<>();
            for (ContentBlock.ToolUse toolUse : turn.toolUses()) {
                resultBlocks.add(executeTool(toolUse));
            }
            session.add(new Message(Role.USER, resultBlocks));
        }
    }

    private ContentBlock executeTool(ContentBlock.ToolUse toolUse) throws InterruptedException {
        Tool tool = tools.get(toolUse.name());
        if (tool == null) {
            observer.onToolStart(toolUse.name(), toolUse.input());
            observer.onToolEnd(toolUse.name(), toolUse.id(), false, "未注册的工具");
            return ContentBlock.ToolResult.error(toolUse.id(), "未知工具: " + toolUse.name() + "(未注册)");
        }

        // 权限裁决(ADR-003):deny 直接拒;只读+目录内自动放行;其余询问
        String primary = primaryValue(toolUse.name(), toolUse.input());
        PermissionGate.Verdict verdict = gate.check(toolUse.name(), primary, tool.spec().readOnly(), true);
        if (verdict == PermissionGate.Verdict.DENIED) {
            observer.onToolStart(toolUse.name(), toolUse.input());
            observer.onToolEnd(toolUse.name(), toolUse.id(), false, "命中 deny 规则");
            return ContentBlock.ToolResult.error(toolUse.id(), "权限拒绝:命中 deny 规则。");
        }
        if (verdict == PermissionGate.Verdict.ASK) {
            boolean allowed = approver.confirm(tool.spec(), toolUse.input());
            if (!allowed) {
                observer.onToolStart(toolUse.name(), toolUse.input());
                observer.onToolEnd(toolUse.name(), toolUse.id(), false, "用户拒绝");
                return ContentBlock.ToolResult.error(toolUse.id(), "用户拒绝了该操作。请换一种不越权的方式。");
            }
        }

        observer.onToolStart(toolUse.name(), toolUse.input());
        try {
            ToolResult result = tool.invoke(new ToolContext(cwd, fileState,
                    (toolName, toolInput, reason) -> {
                        // v0.2:工具内 ask 模式;v0.1 由 loop 外部 PermissionGate 统一判断,
                        // 此处回调提供给工具内的动态权限请求(cwd外文件操作等场景)。
                        if (verdict == PermissionGate.Verdict.ASK) {
                            return approver.confirm(tool.spec(), toolUse.input());
                        }
                        return true;
                    }), toolUse.input());
            observer.onToolEnd(toolUse.name(), toolUse.id(), true, preview(result.content()));
            return ContentBlock.ToolResult.ok(toolUse.id(), result.content());
        } catch (ToolException e) {
            observer.onToolEnd(toolUse.name(), toolUse.id(), false, e.getMessage());
            return ContentBlock.ToolResult.error(toolUse.id(), e.getMessage());
        } catch (IOException e) {
            observer.onToolEnd(toolUse.name(), toolUse.id(), false, e.getMessage());
            return ContentBlock.ToolResult.error(toolUse.id(), "工具执行出错: " + e.getMessage());
        }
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
