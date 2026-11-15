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
    /** R496:角色声明 model 时的 provider 工厂(默认走环境选型)。 */
    private final RoleProviderFactory roleProviderFactory;
    /**
     * 批次 6 §2.7 / 批次 7 §2.13:本会话共享的 Hooks 实例。每个子 loop 都复用它 ——
     * 子代理不各自 load、不各自 fire SessionStart。批次 7 起由顶层装配<b>直接注入</b>
     * (见 7 参构造),不再在 SubAgents 内部 Hooks.load,跨装配点合并为每会话一次。
     */
    private final dev.jclaudecode.tool.Hooks hooks;

    /** 供应当前主 provider:兼容 /model 切换后子代理跟随新模型。 */
    public interface ChatProviderHolder {
        dev.jclaudecode.llm.ChatProvider get();
    }

    /** 供应当前主 observer:兼容 REPL/TUI 各自创建的回调。 */
    public interface ObserverHolder {
        ToolObserver get();
    }

    /**
     * R496:按模型名构造 provider 的接缝(生产实现 {@link dev.jclaudecode.llm.Providers#fromEnv})。
     *
     * <p>做成接口是为了让测试能验证"角色声明的 model 真的被用来建 provider",
     * 而不必去摆环境变量、更不必发真实网络请求。
     */
    public interface RoleProviderFactory {
        dev.jclaudecode.llm.ChatProvider forModel(String model);
    }

    public SubAgents(ChatProviderHolder providerHolder, ObserverHolder observerHolder,
                     PermissionGate gate, Path cwd, Path mainTranscriptDir) {
        this(providerHolder, observerHolder, gate, cwd, mainTranscriptDir,
                dev.jclaudecode.llm.Providers::fromEnv,
                dev.jclaudecode.tool.Hooks.load(cwd.toAbsolutePath().normalize()));
    }

    /** R496 测试接缝:显式注入"按模型名建 provider"的工厂。 */
    SubAgents(ChatProviderHolder providerHolder, ObserverHolder observerHolder,
              PermissionGate gate, Path cwd, Path mainTranscriptDir,
              RoleProviderFactory roleProviderFactory) {
        this(providerHolder, observerHolder, gate, cwd, mainTranscriptDir, roleProviderFactory,
                dev.jclaudecode.tool.Hooks.load(cwd.toAbsolutePath().normalize()));
    }

    /**
     * 批次 7 §2.13 会话级共享构造:直接复用外层(顶层装配)已加载的 {@code sharedHooks},
     * <b>不再自行 Hooks.load</b> —— 主 loop、SubAgents、onUserPromptSubmit 共用同一实例,
     * 每会话只读一次两层 settings.json。5/6 参 public/测试接缝签名一字未动,仍走"自行加载"
     * 路径(经 7 参构造),生产默认行为不变。
     *
     * <p><b>安全语义一字不动</b>:{@link Approver#alwaysDeny()}、只读四件套、角色前缀、
     * R523 越界读修复整段逻辑都在 {@link #run} 里,本构造只改 hooks 的来源。
     */
    SubAgents(ChatProviderHolder providerHolder, ObserverHolder observerHolder,
              PermissionGate gate, Path cwd, Path mainTranscriptDir,
              RoleProviderFactory roleProviderFactory,
              dev.jclaudecode.tool.Hooks sharedHooks) {
        this.roleProviderFactory = roleProviderFactory;
        this.providerHolder = providerHolder;
        this.observerHolder = observerHolder;
        this.gate = gate;
        this.cwd = cwd;
        this.subDir = mainTranscriptDir.resolve("subagents");
        this.hooks = sharedHooks;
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
        dev.jclaudecode.llm.ChatProvider subProvider = providerFor(role);
        registerIfAllowed(readOnly, role, "Read", new ReadTool());
        registerIfAllowed(readOnly, role, "Glob", new GlobTool());
        registerIfAllowed(readOnly, role, "Grep", new GrepTool());
        registerIfAllowed(readOnly, role, "RepoMap", new RepoMapTool());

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
        // 批次 6 §2.7:复用外层已加载的 hooks —— 子代理不重读配置、不重复触发 SessionStart;
        // 下方 approver/只读工具集/角色前缀等安全语义一律不变(R523 越界读修复不受影响)
        AgentLoop subLoop = new AgentLoop(subProvider, readOnly, gate,
                // 审查 P1 修复:子循环的 approver 恒拒绝。静态只读四件套在 cwd 内由 gate 直接放行,
                // 能走到 approver 的只剩路径工具的越界读取 —— R523(挂账 1)起 preflight 已传入
                // 真实 insideCwd,区外读在 preflight 就被问,此处恒拒绝即直接 DENIED(此前要等
                // ReadTool 执行期动态询问才被拒)。此前此处 alwaysAllow,模型可借 task 子代理
                // 零确认读取 cwd 之外的任意文件(主对话读越界要弹确认,子代理反而免确认,
                // 等于开了读侧后门)。拒绝后以可读错误回报,循环不炸。
                Approver.alwaysDeny(),
                sub, cwd, null,
                AgentLoop.DEFAULT_MAX_TOKENS, SUB_MAX_TURNS, prefixed, hooks);
        // 角色前缀拼在提示词头部:内置 explore 前缀为空串,行为与轮3/轮4 完全一致
        AgentLoop.TurnResult result = subLoop.runOnce(rolePrefix + prompt, null);
        return result.finalText();
    }

    /**
     * R496:解析该角色该用哪个 provider。
     *
     * <p>角色写了 {@code model} 就<b>另建一个 provider</b>(复用环境选型与密钥预检),
     * 否则沿用当前主 provider({@link ChatProviderHolder})——后者保证主对话 {@code /model}
     * 切换后子代理跟着走。
     *
     * <p><b>为什么不静默降级</b>:模型名写错、或该供应商缺密钥时,如果悄悄用回默认模型,
     * 用户会以为子代理在用便宜模型而实际没有 —— 这种"看起来生效了"的偏差比直接失败难查得多。
     * 故此处把失败原样升级成点名到角色与模型的可读异常。
     *
     * @param role 已解析的角色;null(不该发生)时跟随主 provider
     * @return 这个子代理要用的 provider
     * @throws IllegalArgumentException 角色声明的 model 无法启用
     */
    private dev.jclaudecode.llm.ChatProvider providerFor(AgentRoles.Role role) {
        if (role == null || role.model() == null || role.model().isBlank()) {
            return providerHolder.get();
        }
        String model = role.model().strip();
        try {
            return roleProviderFactory.forModel(model);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("角色 " + role.name() + " 声明的 model(" + model
                    + ")无法启用: " + e.getMessage()
                    + "(检查 JCC_PROVIDER/*_API_KEY,或删掉该角色的 model 行以跟随主模型)", e);
        }
    }

    /**
     * R476/R494:按角色 frontmatter 注册只读工具。
     *
     * <p><b>两个名单都只能收窄</b>:{@code tools} 非 null 时名字必须在内;
     * {@code disallowedTools} 命中则不注册。冲突时<b>黑名单优先</b>(更严的一侧胜出)。
     * 两条路径的结果都只可能是"工具变少",写错名字不会扩权,安全方向正确 ——
     * 这也是为什么这里不需要对未知工具名报错:它本来就注册不上。
     */
    static void registerIfAllowed(ToolRegistry registry, AgentRoles.Role role,
                                          String name, dev.jclaudecode.tool.Tool tool) {
        if (role != null) {
            java.util.List<String> allow = role.allowedTools();
            if (allow != null && allow.stream().noneMatch(a -> a.equalsIgnoreCase(name))) {
                return;
            }
            java.util.List<String> deny = role.disallowedTools();
            if (deny != null && deny.stream().anyMatch(d -> d.equalsIgnoreCase(name))) {
                return;
            }
        }
        registry.register(tool);
    }
}
