package dev.jclaudecode.cli;

import dev.jclaudecode.loop.AgentLoop;
import dev.jclaudecode.loop.Approver;
import dev.jclaudecode.loop.ToolObserver;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.tool.GlobTool;
import dev.jclaudecode.tool.GrepTool;
import dev.jclaudecode.tool.PermissionGate;
import dev.jclaudecode.tool.ReadTool;
import dev.jclaudecode.tool.RepoMapTool;
import dev.jclaudecode.tool.TaskTool;
import dev.jclaudecode.tool.ToolRegistry;

import java.nio.file.Path;
import java.util.List;

/**
 * 子代理运行时(notes/323,轮3 串行版):把子任务提示词跑成一个独立的只读 Agent 循环。
 *
 * <p><b>静态只读工具集</b>:Read/Glob/Grep/RepoMap——子代理物理上接触不到
 * 写类/执行类工具,越权不可能发生(对应 SAEP 里 explore 角色的能力边界)。</p>
 *
 * <p><b>独立子会话</b>:每次派发新建一个子会话文件
 * ({@code ~/.jcc/subagents/<主会话id>-<序号>.jsonl}),子过程可追溯、
 * 崩溃不损主会话,主会话里只回填最终结论。</p>
 *
 * <p><b>角色(notes/332,轮12)</b>:subagent 名先经 {@link AgentRoles} 解析——
 * 内置 {@code explore} 恒可用;{@code agents/<名>.md} 自定义角色把正文作为
 * 提示词前缀拼在子任务头部。角色只改提示词不改能力:工具集始终是静态只读集。</p>
 *
 * <p><b>事件归属</b>:子循环的工具回调加 {@code [task:NAME]} 前缀转给主 observer
 * (对应 SAEP 的 taskId 分组;轮4 并行时升级)。</p>
 */
public final class SubAgents implements TaskTool.SubAgentRunner {

    /** 子循环轮数上限:探索类任务 15 轮足够,防子代理失控拖长主任务。 */
    static final int SUB_MAX_TURNS = 15;

    private final ChatProviderHolder providerHolder;
    private final ObserverHolder observerHolder;
    private final PermissionGate gate;
    private final Path cwd;
    private final Path subDir;

    /** 供应当前主 provider:兼容 /model 切换后子代理跟随新模型。 */
    public interface ChatProviderHolder {
        dev.jclaudecode.llm.ChatProvider get();
    }

    /** 供应当前主 observer:兼容 REPL/TUI 各自创建的回调。 */
    public interface ObserverHolder {
        ToolObserver get();
    }

    public SubAgents(ChatProviderHolder providerHolder, ObserverHolder observerHolder,
                     PermissionGate gate, Path cwd, Path mainTranscriptDir) {
        this.providerHolder = providerHolder;
        this.observerHolder = observerHolder;
        this.gate = gate;
        this.cwd = cwd;
        this.subDir = mainTranscriptDir.resolve("subagents");
    }

    @Override
    public String run(String subagent, String prompt) throws Exception {
        // 角色解析(notes/332,轮12):agents/<名>.md 自定义角色;一次加载复用给解析与报错名单。
        // 未知角色报错并列出可用名单(TaskTool 会转成 is_error 回给模型,模型据此改名重试)。
        List<AgentRoles.Role> roles = AgentRoles.load(cwd);
        String rolePrefix = AgentRoles.resolvePrompt(roles, subagent);
        if (rolePrefix == null) {
            throw new IllegalArgumentException("未知子代理: " + subagent
                    + "(可用: " + AgentRoles.names(roles) + ")");
        }
        ToolRegistry readOnly = new ToolRegistry();
        // R476:角色 frontmatter 的 tools: 白名单——只能从只读四件套**收窄**,不可能扩权
        AgentRoles.Role role = AgentRoles.resolveRole(roles, subagent);
        java.util.List<String> allow = role == null ? null : role.allowedTools();
        registerIfAllowed(readOnly, allow, "Read", new ReadTool());
        registerIfAllowed(readOnly, allow, "Glob", new GlobTool());
        registerIfAllowed(readOnly, allow, "Grep", new GrepTool());
        registerIfAllowed(readOnly, allow, "RepoMap", new RepoMapTool());

        Session sub = Session.create(subDir);
        // Session 无需关闭:每次 add 都是原子写盘(tmp+rename),不持有长连接资源
        ToolObserver main = observerHolder.get();
        ToolObserver prefixed = main == null ? ToolObserver.noop() : new ToolObserver() {
            @Override
            public void onToolStart(String toolName, com.fasterxml.jackson.databind.JsonNode input) {
                main.onToolStart("[task:" + subagent + "] " + toolName, input);
            }

            @Override
            public void onToolEnd(String toolName, String toolUseId, boolean success, String resultPreview) {
                main.onToolEnd("[task:" + subagent + "] " + toolName, toolUseId, success, resultPreview);
            }

            @Override
            public void onCompaction(String summaryPreview, int preservedMessages) {
                main.onCompaction(summaryPreview, preservedMessages);
            }
        };
        AgentLoop subLoop = new AgentLoop(providerHolder.get(), readOnly, gate,
                // 审查 P1 修复:子循环的 approver 恒拒绝。静态只读四件套在 cwd 内由 gate 直接放行,
                // 能走到 approver 的只剩 ReadTool 的"目录外动态询问"——此前此处 alwaysAllow,
                // 模型可借 task 子代理零确认读取 cwd 之外的任意文件(主对话读越界要弹确认,
                // 子代理反而免确认,等于开了读侧后门)。拒绝后 ReadTool 以可读 ToolException
                // 报"路径在工作目录之外,已拒绝",循环不炸。
                Approver.alwaysDeny(),
                sub, cwd, null,
                AgentLoop.DEFAULT_MAX_TOKENS, SUB_MAX_TURNS, prefixed);
        // 角色前缀拼在提示词头部:内置 explore 前缀为空串,行为与轮3/轮4 完全一致
        AgentLoop.TurnResult result = subLoop.runOnce(rolePrefix + prompt, null);
        return result.finalText();
    }

    /**
     * R476:按白名单注册只读工具;allow=null 表示不限。白名单里写了未知工具名只告警不注册
     * (收窄语义下,写错名字的结果是工具变少而不是变多,安全方向正确)。
     */
    private static void registerIfAllowed(ToolRegistry registry, java.util.List<String> allow,
                                          String name, dev.jclaudecode.tool.Tool tool) {
        if (allow != null && allow.stream().noneMatch(a -> a.equalsIgnoreCase(name))) {
            return;
        }
        registry.register(tool);
    }
}
