package dev.jclaudecode.loop;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import dev.jclaudecode.llm.AssistantTurn;
import dev.jclaudecode.llm.ChatProvider;
import dev.jclaudecode.llm.TurnRequest;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;
import dev.jclaudecode.model.Role;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.tool.SettingsManager;
import dev.jclaudecode.tool.PermissionGate;
import dev.jclaudecode.tool.PathSafety;
import dev.jclaudecode.tool.ReadTool;
import dev.jclaudecode.tool.Tool;
import dev.jclaudecode.tool.ToolContext;
import dev.jclaudecode.tool.ToolSpec;
import dev.jclaudecode.tool.ToolException;
import dev.jclaudecode.tool.ToolRegistry;
import dev.jclaudecode.tool.ToolResult;
import dev.jclaudecode.tool.TruncateService;

import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Duration;
import dev.jclaudecode.llm.WithRetry;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Agent 主循环(FR-01/02/03,ADR-001/002/003):把一条用户消息推进到"模型给出不再调用工具的最终答复"。
 *
 * <p><b>一轮 turn 的完整流程</b>(下面 2~5 步在 {@code runOnce} 内反复执行,直到命中终止条件):
 * <ol>
 *   <li><b>用户输入落盘</b>:先写入 {@link Session},保证崩溃/中断后可恢复(FR-04);</li>
 *   <li><b>准备请求消息</b>:先做压缩判定 —— 估算超过有效窗口时,先试零成本的微压缩视图
 *       ({@link MicroCompactor}),仍超阈值才做全量 LLM 摘要压缩({@link AutoCompactor});
 *       再做消息规范化,合并相邻同角色消息,因为 API 要求 user/assistant 严格交替;</li>
 *   <li><b>请求模型</b>:带上系统提示、消息历史与全部工具定义发起流式调用,拿回一个 {@link AssistantTurn};</li>
 *   <li><b>执行工具并回填</b>:assistant 消息先落盘,再执行其 {@code tool_use} 块,
 *       结果以 {@code tool_result} 形式追加为一条 user 消息。工具被拒绝或执行报错时,
 *       不是中断循环,而是把 {@code is_error} 结果回给模型,让模型自行换策略(FR-21);</li>
 *   <li><b>回到第 2 步</b>,由 token 估算决定是否需要压缩。</li>
 * </ol>
 * 终止条件只有三个:模型本轮不再请求工具(停因 {@code end_turn},正常结束)、
 * 工具轮数达到 {@code maxTurns}(返回提示文本而非抛异常)、或线程被中断(抛 {@link InterruptedException})。
 *
 * <p><b>工具并行判据</b>:模型可能在一轮里一次请求多个 {@code tool_use}。能否并发取决于
 * {@code tool.spec().readOnly()}(见 {@code isParallelSafe}):只读工具直接并发;
 * 非只读工具中仅 {@code Bash} 再按命令级只读判定({@link PermissionGate#isReadOnlyCommand})
 * 决定,其余写工具一律主线程串行 —— 因为并发写同一文件会带来副作用顺序不确定和 mtime 竞争(notes/31 D1)。
 *
 * <p><b>协作方</b>:{@link ChatProvider}(模型协议)、{@link ToolRegistry} + {@link PermissionGate} +
 * {@link Approver}(工具与权限)、{@link Session}(持久化)、{@link AutoCompactor} / {@link MicroCompactor}
 * (上下文压缩)、{@link TokenEstimator}(触发阈值)、{@link ToolObserver}(进度回调)。
 */
public final class AgentLoop {

    /** 单次模型输出 token 上限的默认值;构造器传入 maxTokens &lt;= 0 时使用。 */
    public static final int DEFAULT_MAX_TOKENS = 8192;
    /** 一条用户消息允许的工具轮数上限默认值;构造器传入 maxTurns &lt;= 0 时使用。 */
    public static final int DEFAULT_MAX_TURNS = 30;

    /**
     * 单轮模型请求的总时长上限(所有 attempt 累计;外部 review P1「流请求无总时长上限」)。
     * 配合 connectTimeout + 响应头 timeout + 流内空闲看门狗,兜住
     * "provider 反复重试仍无限挂起"的极端场景。
     */
    static final Duration MAX_TURN_DURATION = Duration.ofMinutes(30);

    /**
     * 单轮总时长守卫(外部 review P1):重试循环外层记 startNanos,每轮 attempt 前累计检查,
     * 超过 {@link #MAX_TURN_DURATION} 即抛可读异常中止,防止某 provider 无限挂起重试。
     */
    static void enforceTurnDuration(long startNanos) throws IOException {
        if (turnDurationExceeded(startNanos, System.nanoTime())) {
            throw new IOException("单轮耗时超过 " + MAX_TURN_DURATION.toMinutes() + " 分钟,已中止");
        }
    }

    /** 纯函数判定(便于单测):从 startNanos 到 nowNanos 是否已达单轮时长上限。 */
    static boolean turnDurationExceeded(long startNanos, long nowNanos) {
        return nowNanos - startNanos > MAX_TURN_DURATION.toNanos();
    }

    /**
     * 工具执行耗时格式化(notes/179 D1):&lt;1000ms → "{N}ms";
     * ≥1000ms → "{X.Y}s"(一位小数);≥60s → "{M}m {S}s"。
     *
     * @param nanos 耗时纳秒;负值按 0 处理
     * @return 易读时长文本,如 "35ms"、"1.2s"、"2m 5s"
     */
    public static String formatDuration(long nanos) {
        long ms = Math.max(0, nanos) / 1_000_000;
        if (ms < 1000) {
            return ms + "ms";
        }
        long totalSeconds = ms / 1000;
        if (totalSeconds < 60) {
            return String.format(Locale.ROOT, "%.1fs", totalSeconds + (ms % 1000) / 1000.0);
        }
        long minutes = totalSeconds / 60;
        long seconds = totalSeconds % 60;
        return minutes + "m " + seconds + "s";
    }

    /**
     * 一次 runOnce 的出口信息。
     *
     * @param finalText    模型最终答复的纯文本(assistant 消息中所有 text 块拼接);命中 max_turns 时为提示文本
     * @param toolTurns    本轮实际执行的工具轮数(不含最终答复那一轮)
     * @param stopReason   模型停因(如 {@code end_turn}),或 {@code "max_turns"} 表示轮数用尽
     * @param tokenStatus  结束时上下文占用状态文本,由 {@link TokenEstimator#statusText} 生成
     */
    public record TurnResult(String finalText, int toolTurns, String stopReason, String tokenStatus) {
    }

    private final ChatProvider provider;
    private final ToolRegistry tools;
    /**
     * 最近工具耗时(notes/54):毫秒,供状态行读取。
     *
     * <p>R542(P3-4)：并发只读工具的 invokeTool 跑在虚拟线程上，多个写者会让显示值串号
     *（volatile 保证可见性，不保证“哪个是最后一次的”）。这是**展示层噪声**，不影响结果、
     * 配对或裁决，故不做 ThreadLocal 化；状态行读到的耗时可能属于另一个并发工具。
     */
    volatile long lastToolDurationMs;

    /**
     * R514:注册表只读访问(TUI 的 /mcp 面板等观测命令用)。
     * 只读不写 —— 生命周期与变更仍归 loop/MCP 回调,调用方不得 register/unregister。
     */
    public ToolRegistry registry() {
        return tools;
    }
    public long lastToolDurationMs() { return lastToolDurationMs; }
    private final PermissionGate gate;
    private final Approver approver;
    private final Session session;
    private final Path cwd;
    private final String systemPrompt;
    private final int maxTokens;
    private final int maxTurns;
    private final ToolObserver observer;
    /**
     * 会话级用量累计(notes/337)。默认取进程共享实例,这样 /model 切换重建 loop 后
     * 累计不会归零;测试可 {@link #setUsageTracker} 注入隔离实例。
     */
    private dev.jclaudecode.llm.UsageTracker usageTracker = dev.jclaudecode.llm.UsageTracker.shared();

    /** 当前用量累计器(供 {@code /usage} 与状态行读取)。 */
    public dev.jclaudecode.llm.UsageTracker usageTracker() {
        return usageTracker;
    }

    /** 测试接缝:注入隔离的用量累计器。 */
    public void setUsageTracker(dev.jclaudecode.llm.UsageTracker tracker) {
        if (tracker != null) {
            this.usageTracker = tracker;
        }
    }
    /** 压缩配置(FR-07b,notes/12):context 上限 / buffer 安全垫 / 尾段预算 / 总结输出上限。 */
    private final int contextLimit;
    private final int compactBuffer;
    private final int compactKeepTokens;
    private final int compactSummaryMaxTokens;
    private final dev.jclaudecode.tool.FileStateCache fileState = new dev.jclaudecode.tool.FileStateCache();
    /**
     * 文件检查点(notes/367,阶段十 G56):Edit/Write 落盘前快照,供 /restore 回滚。
     * 以 cwd 为根落盘,与 /model 重建 loop 无关(重建后历史检查点仍可恢复)。
     */
    private final dev.jclaudecode.tool.Checkpoints checkpoints;
    /**
     * 生命周期 hooks(notes/370,阶段十 G54):PreToolUse 可阻断/PostToolUse/Stop。
     * 从 settings.json 两层加载;崩溃/超时只警告不炸主循环。
     */
    private final dev.jclaudecode.tool.Hooks hooks;
    /**
     * 会话级"已注入约定目录"集合(notes/366,阶段十 G55):Read 触达子目录时,
     * 该目录链上的 JCC.md 注入一次即登记,防止同一约定反复进上下文。
     *
     * <p>必须是并发集合(审查 §2.10,round 490):一轮里多个 Read 会被并行批同时执行,
     * 而 {@code subdirectorySection} 是在 {@code dynamicLock} <b>之外</b>调用的
     * (锁只保护 dynamicSystem 的追加)。普通 {@code HashSet} 在并发 add 下会丢元素、
     * 重复注入,最坏损坏内部桶链。改用并发集合后"只注入一次"的语义在并发下才成立。
     */
    private final Set<Path> injectedConventions = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** 运行期动态追加的 system 段(子目录约定注入的落点);并发由 {@code #dynamicLock} 保护。 */
    private final StringBuilder dynamicSystem = new StringBuilder();
    private final Object dynamicLock = new Object();

    /** 文件检查点存取(供 {@code /restore} 命令;cwd 根,跨 /model 重建持续)。 */
    public dev.jclaudecode.tool.Checkpoints checkpoints() {
        return checkpoints;
    }

    /**
     * 本 loop 正在写的会话（spike · T1-23）。
     *
     * <p>供 {@code /usage --detail} 读逐调用原始记录、{@code /usage --rebuild}
     * 从原始记录重建派生聚合视图。刻意只暴露会话对象本身、不在这里再加一层包装：
     * 计量的事实来源就是会话转写，多一层转发只会多一处漂移点。</p>
     *
     * @return 本 loop 持有的会话（非 null）
     */
    public dev.jclaudecode.session.Session session() {
        return session;
    }

    /**
     * 插话注入消息的前缀(notes/321):向模型标识这是运行中的用户补充,自带表意,不改 system prompt。
     * 同时是会话回放时识别插话的判据。
     */
    public static final String STEER_PREFIX = "[用户实时补充] ";
    /** 单条插话长度上限,超出部分截断(对齐 soloncode-ref SteerInterceptor.MAX_TEXT_LENGTH)。 */
    public static final int MAX_STEER_TEXT_LENGTH = 4096;

    /**
     * 运行中插话邮箱(notes/321,学自 soloncode-ref SteerInterceptor):
     * 用户在任务运行期间提交的补充/纠偏文本暂存于此,不打断进行中的模型流与工具调用;
     * 在下一次组装请求前(新的推理回合开始时)排空注入。volatile 语义由并发队列保证。
     */
    private final java.util.concurrent.ConcurrentLinkedQueue<String> steerBox =
            new java.util.concurrent.ConcurrentLinkedQueue<>();

    /**
     * 提交一条运行中插话(steer)。仅在 {@link #runOnce} 执行期间调用才会生效:
     * 任务未运行时提交的插话会在下一次 runOnce 的首个推理回合被当作排队输入落盘。
     *
     * @param text 插话文本;空白视为无效返回 false,超长部分截断
     * @return 是否成功入箱
     */
    public boolean steer(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        String t = text.strip();
        if (t.length() > MAX_STEER_TEXT_LENGTH) {
            // R542(P2-4)：走安全截断 —— steer 文本是直接进会话发给模型的内容，
            // 把代理对劈成半个会产生不可编码的孤立高位代理（乱码而非报错）。
            t = TruncateService.safeCut(t, MAX_STEER_TEXT_LENGTH);
        }
        steerBox.add(t);
        return true;
    }

    /** 邮箱当前是否还有未消费的插话(测试/交互层提示用)。 */
    boolean hasPendingSteers() {
        return !steerBox.isEmpty();
    }

    /** 排空邮箱。 */
    private List<String> drainSteers() {
        List<String> out = new ArrayList<>();
        for (String s; (s = steerBox.poll()) != null; ) {
            out.add(s);
        }
        return out;
    }

    /**
     * 无悬挂兜底(notes/321,对齐 Codex issue #15842 教训):runOnce 正常出口处邮箱若仍有残留
     * (如模型直接答复、没有进入第二个推理回合),绝不允许"已接受但永不生效"——
     * 转为普通用户消息落盘,随下一次请求发给模型(等效 soloncode-ref 的 steer_dropped 转排队)。
     */
    private void drainSteersAsQueued() throws IOException {
        for (String s : drainSteers()) {
            session.add(Message.userText(s));
        }
    }

    /**
     * 孤儿 tool_use 回填(notes/336/337):本轮产出了 tool_use 块但不会真的执行它们时,
     * 必须补一批 {@code is_error} 的 tool_result 紧跟其后,否则下一次请求带着未配对的
     * tool_use 发出去,模型侧必 400 且重试无用——会话就此永久卡死。
     *
     * @param turn   本轮结果
     * @param reason 写进 tool_result 的解释文案(让模型知道为什么没执行)
     */
    private void backfillOrphanToolResults(AssistantTurn turn, String reason) throws IOException {
        if (turn == null || turn.toolUses().isEmpty()) {
            return;
        }
        List<ContentBlock> orphans = new ArrayList<>();
        for (ContentBlock.ToolUse tu : turn.toolUses()) {
            orphans.add(ContentBlock.ToolResult.error(tu.id(), reason));
        }
        session.add(new Message(Role.USER, orphans));
    }

    /**
     * 记录本轮用量(notes/337):供应商回了 usage 就记实测,没回就用 TokenEstimator 估——
     * 估算不是"凑数":若完全不计,预算熔断在自建网关上会永远不触发,给出虚假的安全感。
     *
     * @param request 本轮实际发出的请求(用于估算输入侧)
     * @param turn    本轮结果(用于估算输出侧)
     */
    private void recordUsage(TurnRequest request, AssistantTurn turn) {
        String providerId = provider == null ? null : provider.info().id();
        String modelId = provider == null ? null : provider.info().model();
        long now = System.currentTimeMillis();
        if (turn != null && turn.usage() != null && turn.usage().isKnown()) {
            usageTracker.addMeasured(turn.usage());
            // spike(T1-23):逐调用原始粒度同时落到会话转写 —— 内存累计器会随进程退出消失、
            // recentTurns 只留 20 条,只有转写里这一行是"可回溯到某一轮"的依据。
            persistUsage(new dev.jclaudecode.session.UsageRecord(true,
                    turn.usage().inputTokens(), turn.usage().outputTokens(),
                    turn.usage().cacheReadTokens(), turn.usage().cacheCreationTokens(),
                    providerId, modelId, now));
            return;
        }
        int input = TokenEstimator.estimate(request.messages())
                + (request.system() == null ? 0 : TokenEstimator.estimate(List.of(Message.userText(request.system()))));
        int output = turn == null ? 0 : TokenEstimator.estimateMessage(Message.assistant(turn.blocks()));
        usageTracker.addEstimated(input, output);
        persistUsage(new dev.jclaudecode.session.UsageRecord(false, input, output, -1, -1,
                providerId, modelId, now));
    }

    /**
     * 把一条用量记录追加到会话转写（spike · T1-23）。
     *
     * <p><b>为什么吞掉 IOException 并只告警</b>：计量落盘失败不该打断用户正在做的任务
     * —— 消息落盘的失败要上报（用户输入不能丢），计量是旁路事实记录，降级为告警更合适。
     * 这与"宁可如实说未知，也不假装成功"同一取向：告警里写清失败原因，不假装已记录。</p>
     *
     * @param record 用量记录
     */
    private void persistUsage(dev.jclaudecode.session.UsageRecord record) {
        try {
            session.addUsage(record);
        } catch (IOException e) {
            System.err.println("[警告] 用量记录未能落盘(不影响本轮任务): " + e.getMessage());
        }
    }

    /**
     * 便捷构造器:不传观察者(用 {@link ToolObserver#noop()}),压缩配置全部读取环境变量。
     *
     * @param provider     模型供应商适配层,屏蔽各家协议差异,只经 {@link ChatProvider#stream} 使用
     * @param tools        工具注册表,同时提供 {@code ToolSpec} 定义(发给模型的工具清单)与执行入口
     * @param gate         权限网关,判定 allow / deny / ask;本类只读判定结果,不修改规则集
     * @param approver     交互层裁决者:gate 判 ask 时向用户弹选择。headless 或测试可注入
     *                     {@link Approver#alwaysAllow()} / {@link Approver#alwaysDeny()}
     * @param session      会话存储;每条消息都先落盘再进入下一轮,故进程崩溃后可用 --resume 恢复(FR-04)
     * @param cwd          当前工作目录,内部会转成绝对路径;工具执行与权限规则落盘均以它为基准
     * @param systemPrompt 系统提示词;传 null 时回退 {@link SystemPrompts#DEFAULT}。
     *                     生产路径通常先由 {@link SystemPrompts#build} 分层组装后再传入
     * @param maxTokens    单次请求的模型输出上限;{@code <= 0} 时取 {@link #DEFAULT_MAX_TOKENS}(8192)
     * @param maxTurns     一条用户消息最多执行多少轮工具;{@code <= 0} 时取 {@link #DEFAULT_MAX_TURNS}(30),
     *                     用尽后不再执行工具,直接把提示文本返回给用户
     */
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

    /**
     * 带进度观察者的构造器:压缩配置仍全部读取环境变量(缺失或非法值回退下列默认值)。
     *
     * @param provider     模型供应商适配层,见同族构造器的同名参数
     * @param tools        工具注册表
     * @param gate         权限网关
     * @param approver     交互层裁决者
     * @param session      会话存储
     * @param cwd          当前工作目录
     * @param systemPrompt 系统提示词,传 null 回退 {@link SystemPrompts#DEFAULT}
     * @param maxTokens    单次输出上限,{@code <= 0} 取 8192
     * @param maxTurns     工具轮数上限,{@code <= 0} 取 30
     * @param observer     工具开始/结束与压缩的回调,用于 TUI 实时显示;传 null 等价 {@link ToolObserver#noop()}。
     *                     回调可能来自并发的虚拟线程,实现方需自行保证线程安全
     * @see #AgentLoop(ChatProvider, ToolRegistry, PermissionGate, Approver, Session, Path, String, int, int, ToolObserver, int, int, int, int)
     */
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

    /**
     * 测试/内部用构造器:显式传入压缩配置,便于复现触发阈值(包内可见,不属于对外 API)。
     * 前 9 个参数(provider … observer)语义同公开构造器,此处一并列出以免文档缺项。
     *
     * @param provider     模型供应商适配层
     * @param tools        工具注册表
     * @param gate         权限网关
     * @param approver     交互层裁决者
     * @param session      会话存储
     * @param cwd          当前工作目录
     * @param systemPrompt 系统提示词,传 null 回退 {@link SystemPrompts#DEFAULT}
     * @param maxTokens    单次输出上限,{@code <= 0} 取 8192
     * @param maxTurns     工具轮数上限,{@code <= 0} 取 30
     * @param observer     进度回调,传 null 等价 {@link ToolObserver#noop()}
     * @param contextLimit            模型上下文窗口总容量(典型值 200_000),token 估算的分母
     * @param compactBuffer           安全垫:为下一轮模型输出预留的 token,实际触发阈值为
     *                                {@code contextLimit - compactBuffer}(典型值 20_000)
     * @param compactKeepTokens       全量压缩时"最近尾段"保留的 token 预算(典型值 8_000),
     *                                超出预算的旧消息才交给 LLM 总结
     * @param compactSummaryMaxTokens 总结模型一次输出的 token 上限(典型值 4_096,不宜过大,
     *                                否则摘要本身会挤占上下文)
     */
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
        // 现有 public 构造器的终点:自行加载配置、自行触发会话启动(对外行为保持不变)
        this(provider, tools, gate, approver, session, cwd, systemPrompt, maxTokens, maxTurns, observer,
                contextLimit, compactBuffer, compactKeepTokens, compactSummaryMaxTokens,
                null, true);
    }

    /**
     * 批次 6 §2.7 外层注入构造:复用调用方<b>已加载</b>的 {@code Hooks} 实例。
     *
     * <p><b>为什么需要</b>:子代理是同一用户会话里的子任务,不是新会话。此前每个子代理
     * 都走上面的构造器,{@code new AgentLoop} 一次就重读一遍两层 settings.json 并再
     * fire 一次 SessionStart —— 派发 N 个子代理就重复 N 次。本构造器复用外层实例,
     * <b>不 load、不 fire SessionStart</b>,但 PreToolUse/PostToolUse/Stop/PreCompact
     * 等其余事件全部照常(子代理仍受 hooks 约束)。
     *
     * <p><b>为什么 public 构造器一个都不改</b>:9/10 参数两个 public 构造器与依赖它们的
     * 多个测试保持原签名;这里只新增重载,把"是否复用/是否 fire"收在下面的私有核心构造里,
     * 不出现第二个平行的装配实现。前 10 个参数语义同 10 参数 public 构造器。
     *
     * @param sharedHooks 外层已加载的 Hooks 实例;由子代理运行时传入
     */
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
            ToolObserver observer,
            dev.jclaudecode.tool.Hooks sharedHooks) {
        this(provider, tools, gate, approver, session, cwd, systemPrompt, maxTokens, maxTurns, observer,
                envInt("JCC_CONTEXT_LIMIT", 200_000),
                envInt("JCC_AUTO_COMPACT_BUFFER", 20_000),
                envInt("JCC_COMPACT_KEEP_TOKENS", 8_000),
                envInt("JCC_COMPACT_SUMMARY_TOKENS", 4_096),
                sharedHooks, false);
    }

    /**
     * 私有核心构造:所有构造器的<b>唯一</b>装配出口。
     *
     * @param sharedHooks      非 null 时复用外层实例,不再读配置;null 时自行 {@code Hooks.load}
     * @param fireSessionStart 是否触发 SessionStart。只有"外层主 loop"传 true;子代理
     *                         (复用外层实例)传 false —— 会话启动事件一次会话恰好一次
     */
    private AgentLoop(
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
            int compactSummaryMaxTokens,
            dev.jclaudecode.tool.Hooks sharedHooks,
            boolean fireSessionStart) {
        this.provider = provider;
        this.tools = tools;
        this.gate = gate;
        this.approver = approver;
        this.session = session;
        this.cwd = cwd.toAbsolutePath().normalize();
        this.systemPrompt = systemPrompt == null ? SystemPrompts.DEFAULT : systemPrompt;
        this.checkpoints = new dev.jclaudecode.tool.Checkpoints(this.cwd);
        this.hooks = sharedHooks != null ? sharedHooks : dev.jclaudecode.tool.Hooks.load(this.cwd);
        // R471:SessionStart 事件(异步 fire-and-forget,不阻塞启动;无配置时零开销)
        // 只在外层主 loop 触发;子代理复用同一实例、不重复触发(批次 6 §2.7)
        if (fireSessionStart) {
            this.hooks.sessionStart("agent-loop");
        }
        this.maxTokens = maxTokens > 0 ? maxTokens : DEFAULT_MAX_TOKENS;
        this.maxTurns = maxTurns > 0 ? maxTurns : DEFAULT_MAX_TURNS;
        this.observer = observer == null ? ToolObserver.noop() : observer;
        this.contextLimit = contextLimit;
        this.compactBuffer = compactBuffer;
        this.compactKeepTokens = compactKeepTokens;
        this.compactSummaryMaxTokens = compactSummaryMaxTokens;
    }

    /**
     * 环境变量整数:缺失/非法时回退默认值。
     *
     * <p>为什么不直接让非法值抛异常:这些都是可选的调优开关,配错了应该静默用默认值继续跑,
     * 而不是让 Agent 启动失败。
     *
     * @param name 环境变量名
     * @param def  缺失或无法解析时使用的默认值
     * @return 解析后的整数,或默认值
     */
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
     * 处理一条用户消息,循环推进直到模型不再请求工具、轮数用尽或被中断。
     *
     * <p>方法本身不捕获异常:模型/网络错误与会话落盘失败以 {@link IOException} 上抛(由上层转成
     * 可读提示,FR-08),用户中断以 {@link InterruptedException} 上抛。工具自身的失败不会上抛 ——
     * 会转成 {@code is_error} 的 tool_result 回给模型,让模型换策略(FR-21)。
     *
     * @param userText 本轮用户输入文本;会立即写入会话
     * @param listener 流式文本增量回调,用于 TUI 实时显示;可为 null(例如压缩时的总结调用)
     * @return 本轮出口信息:最终答复文本、执行的工具轮数、停因与上下文占用状态;
     *         用户在流期间取消时停因记 {@code cancelled},只保留已产出文本(见成功路径取消检查点)
     * @throws IOException          模型请求失败、网络/协议错误,或会话消息落盘失败
     * @throws InterruptedException 用户中断(Ctrl+C,FR-02);线程中断标记会被保留
     */
    public TurnResult runOnce(String userText, ChatProvider.Listener listener)
            throws IOException, InterruptedException {
        return runOnce(userText, List.of(), listener);
    }

    /**
     * 带图片附件的一轮(notes/385,阶段十一 G73):附件作为 user 消息里的
     * {@link ContentBlock.Image} 块,与文本一起发出。
     *
     * <p><b>范围声明</b>:只支持 user 侧附件。Anthropic 允许 {@code tool_result} 里带图片,
     * 但 OpenAI 的 {@code role:tool} 消息只能是纯文本——让工具结果带图会造成
     * "一边有一边没有"的静默差异,违背双 Provider 中立红线,故明确不做。
     *
     * @param userText 本轮用户输入文本;会立即写入会话
     * @param images   图片附件;null 或空列表等价于 {@link #runOnce(String, ChatProvider.Listener)}
     * @param listener 流式文本增量回调,可为 null
     * @throws IOException          模型请求失败、网络/协议错误,或会话消息落盘失败
     * @throws InterruptedException 用户中断;线程中断标记会被保留
     */
    public TurnResult runOnce(String userText, List<ContentBlock.Image> images,
            ChatProvider.Listener listener) throws IOException, InterruptedException {
        // §2.3(第 8 批):一次 runOnce 只在入口清一次取消标志,**不在每个工具轮清零**。
        // 旧实现把清零放在 while 循环体内,于是"工具相位收口检查 → 下一轮 while 顶部清零"
        // 之间存在一个微秒级窗口:此刻到达的 ESC 被无条件抹掉,本轮照常发出完整请求。
        // 移到入口后,各工具轮共享同一个标志,取消会被本轮任一检查点(压缩后重检 /
        // IOException / 成功路径 / 工具相位)捕获并以 cancelled 收口。
        // 红线:字段名/类型/可见性不变(FullscreenLifecycleTest 按名反射读),
        // 下一次 runOnce 仍会清零(TurnCancelTest 的断言保持成立)。
        cancelRequested = false;
        session.add(images == null || images.isEmpty()
                ? Message.userText(userText)
                : userMessageWithImages(userText, images));

        int toolTurns = 0;
        while (true) {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedException("用户中断");
            }
            // 插话注入点(notes/321):每个新推理回合组装请求前排空邮箱,以带前缀的 user 消息入会话。
            // 守卫 1(首轮不注入):本次 runOnce 的原始 prompt 必须先被采样,不篡改初始意图;
            // 首轮前到达的插话由出口处的 drainSteersAsQueued 转为排队输入。
            if (toolTurns > 0) {
                for (String s : drainSteers()) {
                    session.add(Message.userText(STEER_PREFIX + s));
                }
            }
            // 先准备请求消息(可能触发压缩、改写会话),再组装 system(摘要在压缩后已就绪)
            // R542(P2-8) + 第 8 批 §2.3:清零已移到 runOnce 入口(见上方注释),此处**不再清零**。
            // 保留 prepareRequestMessages() 后的重检:auto 压缩会发一次完整的 LLM 摘要调用
            // (可达十几秒),期间用户按「停止」只能置标记(provider 相位 toolPhaseThread 为 null,
            // 中断投递不出去);这一步确保压缩窗口内到达的取消立即收口,而不是等整轮跑完。
            // 原先「清零 + 重检」的两段式在入口清零后简化为「只重检」,行为更强、不会误吞。
            List<Message> requestMessages = prepareRequestMessages();
            if (cancelRequested) {
                // 压缩期间新到达的取消不能被吞：本轮就此收口（停因仍记 cancelled）
                return finishTurn(finishCancelledTurn(null, toolTurns));
            }
            TurnRequest request = new TurnRequest(
                    resolveSystem(), requestMessages, resolveTools(), maxTokens);
            // 重试链(notes/32 D3):429/529/5xx/网络错误自动重试,指数退避+Retry-After;
            // 401/403/422 等客户端错误不重试,直接抛出。
            // 循环条件是 attempt < MAX_ATTEMPTS:MAX_ATTEMPTS 语义是"含首次调用共尝试几次",
            // 用 <= 会多发一次请求(attempt=MAX_ATTEMPTS 那次发出后才被 shouldRetry 拒绝)。
            // 流式增量跟踪(实测缺陷):provider.stream 失败重试会整体重发请求,
            // 若监听器已把前半段文本推给终端,重试后同段内容会再次流入,造成 UI 重复输出。
            // 因此包装一层计数装饰器,记录"是否已产出过非空增量"。
            // B2(P2):取消轮询 listener 与 UI 增量 listener 解耦 —— 无论外部是否传 listener,
            // 都构造内部 DeltaTrackingListener,让 provider 相位始终有 isCancelled() 的消费者;
            // listener==null 时 delegate 用 noop(只影响增量回调不推给用户),不影响取消链路。
            // 修复前 listener==null → trackedListener==null → provider 的
            // "if (listener != null && listener.isCancelled())" 短路,ESC 在 provider 相位 100% 失效。
            DeltaTrackingListener trackedListener = new DeltaTrackingListener(
                    listener == null ? (text -> { }) : listener, () -> cancelRequested);
            AssistantTurn turn = null;
            IOException lastException = null;
            // 单轮总时长守卫起点(外部 review P1):记在重试循环外,按"整个 turn 的所有 attempt 累计"
            long turnTotalStart = System.nanoTime();
            for (int attempt = 0; attempt < WithRetry.MAX_ATTEMPTS; attempt++) {
                enforceTurnDuration(turnTotalStart); // 超 30 分钟立即抛可读异常,不进入重试
                try {
                    turn = provider.stream(request, trackedListener);
                    lastException = null;
                    break;
                } catch (java.util.concurrent.CancellationException cancelled) {
                    // R456(G84):用户取消——已产出的部分文本保留落盘(纯文本 assistant 合法),
                    // 停因记 "cancelled";不重试、不视为错误
                    return finishTurn(finishCancelledTurn(trackedListener, toolTurns));
                } catch (IOException e) {
                    // B1(P1):取消优先于重试。ESC 已置位时,哪怕遇到可重试的 429/网络错误,
                    // 也不得再发第二次请求、更不得为它睡退避 —— 统一按 cancelled 收口
                    // (与 CancellationException 分支同口径)。修复前这里只判 streamedAnyDelta
                    // 与 WithRetry.shouldRetry,全程不读 cancelRequested。
                    if (cancelRequested) {
                        return finishTurn(finishCancelledTurn(trackedListener, toolTurns));
                    }
                    if (trackedListener.streamedAnyDelta) {
                        // 已向终端输出过增量:重试必然导致同段内容重复输出,放弃重试直接抛原异常。
                        // session 不受影响 —— assistant 消息只在成功后才落盘。
                        throw e;
                    }
                    long delay = WithRetry.shouldRetry(e, attempt);
                    if (delay < 0) {
                        throw e; // 不可重试,直接抛出
                    }
                    // R543(P2-1)：末次 attempt 不能再为退避睡觉 —— WithRetry 的口径是
                    // “attempt >= MAX_ATTEMPTS 才放弃”，而本循环上界正是 MAX_ATTEMPTS，于是
                    // 最后一次失败（attempt=MAX_ATTEMPTS-1）仍会睡完才出循环：网关回
                    // Retry-After: 30 时用户盯着“重试…”白等 30 秒，然后拿到本可立即给出的错误。
                    if (attempt + 1 >= WithRetry.MAX_ATTEMPTS) {
                        lastException = e;
                        break; // 没有下一次请求了，不要为它睡觉
                    }
                    lastException = e;
                    // 借用 ToolObserver 输出重试状态:input 构造假 ObjectNode 携带错误信息,
                    // 非真实工具调用,仅用于 UI 展示(区块模式工具行/TUI 工具面板)。
                    observer.onToolStart("重试", JsonNodeFactory.instance.objectNode().put("error", e.getMessage()));
                    WithRetry.sleep(delay);
                }
            }
            if (turn == null) {
                throw lastException != null ? lastException : new IOException("重试耗尽,无有效响应");
            }

            // B1(P1):成功路径的取消检查点。provider 可能没走协作式取消读循环(直接返回
            // end_turn、或取消发生在最后一帧之后),但 ESC 已在流期间置位 —— 修复前本段
            // 没有任何检查,ESC 彻底无效,完整答复照常返回,残留标志还被下一轮开头清零吞掉。
            //
            // 产品语义:流期间用户按了 ESC,取消意图即成立。即使这一轮 turn 已完整产出,
            // 也不把 end_turn 当作正常结果呈现,而是按"部分输出保留"口径收口 ——
            // finishCancelledTurn 把已产出的增量文本作为 assistant 消息落盘(下一轮请求
            // 合法携带),停因记 cancelled,不返回完整答复、不继续后续工具轮;取消不是
            // 错误,不抛异常、不计失败,与 provider 相位/工具相位的取消口径一致。
            if (cancelRequested) {
                return finishTurn(finishCancelledTurn(trackedListener, toolTurns));
            }

            Message assistantMessage = Message.assistant(turn.blocks());
            session.add(assistantMessage);
            recordUsage(request, turn);

            // 预算熔断(notes/337,学自 soloncode-ref --max-budget-usd / 退出码 4):
            // 超限立即收口,并且同样要回填孤儿 tool_result——否则助消息带着 tool_use 落盘却无结果,
            // 下一次 --resume 进来必 400。
            if (usageTracker.overBudget()) {
                backfillOrphanToolResults(turn,
                        "已达本会话成本上限(JCC_MAX_BUDGET_USD=" + usageTracker.budgetUsd()
                                + " USD),该工具调用未执行。可调高上限或开新会话继续。");
                return finishTurn(new TurnResult(
                        "已达本会话成本上限(JCC_MAX_BUDGET_USD=" + usageTracker.budgetUsd()
                                + " USD,当前约 $" + String.format(java.util.Locale.ROOT, "%.4f",
                                usageTracker.costUsd()) + ")。"
                                + "可调高上限后 --resume 继续,或开新会话。/usage 查看明细。",
                        toolTurns, "budget_exceeded",
                        TokenEstimator.statusText(session.messages(), contextLimit)));
            }

            if (!turn.wantsToolUse() || turn.toolUses().isEmpty()) {
                // 孤儿 tool_use 兜底(notes/336,round 396;外部 review P1):
                // 停因不是 tool_use(流被截断 EOF / max_tokens 截断 / OpenAI 兼容后端 finish_reason
                // 标错)但本轮确实产出了 tool_use 块时,assistant 消息已落盘。若不补配对 tool_result,
                // 下一轮请求会带着"没有结果的 tool_use"发出去 —— 模型侧必 400 且重试无用,会话永久卡死。
                // 必须在 drainSteersAsQueued 之前:tool_result 要紧紧跟在含 tool_use 的 assistant 之后。
                backfillOrphanToolResults(turn,
                        "本轮未执行该工具调用:模型停因为 " + turn.stopReason()
                                + "(非 tool_use),可能被输出上限或流中断截断。"
                                + "可直接重试本任务,或把任务拆小后重试。");
                // 无悬挂兜底(notes/321):模型直接答复未进入下一推理回合,残留插话转排队输入落盘,
                // 随下一次请求发给模型,绝不静默丢弃
                drainSteersAsQueued();
                // token 估算显示(notes/09)
                String tokenStatus = TokenEstimator.statusText(session.messages(), contextLimit);
                String text = textOf(turn.blocks());
                return finishTurn(new TurnResult(text, toolTurns, turn.stopReason(), tokenStatus));
            }
            if (toolTurns >= maxTurns) {
                // max_turns 孤立 tool_use 修复(notes/32 D5):
                // assistant 消息已入 session(含 tool_use blocks),若不补 is_error tool_result,
                // 下一轮发送时模型收到无配对 tool_use 的 user 消息会 400。
                // 官方原则:跳过也要回 result(is_error=true)。
                List<ContentBlock> toolResults = new ArrayList<>();
                for (ContentBlock.ToolUse tu : turn.toolUses()) {
                    toolResults.add(ContentBlock.ToolResult.error(tu.id(),
                            "已达工具轮次上限(max_turns=" + maxTurns + ",已执行 " + toolTurns
                                    + " 轮)。可继续发消息继续对话,或用 /compact 压缩上下文后重试(notes/164 D1)。"));
                }
                session.add(new Message(Role.USER, toolResults));
                return finishTurn(new TurnResult(
                        "已达工具轮次上限(max_turns=" + maxTurns + ",本轮工具未执行)。可继续发消息继续对话,或用 /compact 压缩上下文后重试。",
                        toolTurns, "max_turns", TokenEstimator.statusText(session.messages(), contextLimit)));
            }
            toolTurns++;

            // 执行本轮的多个工具调用(FR-17/notes/31:只读工具并行,写工具串行;结果按原顺序收集)
        // 并行状态提示(notes/65 D1):并行工具数>1时告知用户
        long parallelCount = turn.toolUses().stream()
                .filter(u -> { Tool t = tools.get(u.name()); return t != null && t.spec().readOnly(); })
                .count();
        if (parallelCount > 1) {
            observer.onToolStart("[并行执行 " + parallelCount + " 个只读工具]", null);
        }
            // 工具结果必须以 user 角色紧跟在含 tool_use 的 assistant 消息之后:
            // Anthropic 要求 tool_use 与其配对的 tool_result 相邻,顺序/配对被打断会以 400 拒绝,
            // 这也是 AutoCompactor 选边界时要回退的原因。整批结果按 toolUses 原顺序回填(notes/31 D2)。
            List<ContentBlock> resultBlocks;
            try {
                resultBlocks = executeBatch(turn.toolUses());
            } catch (InterruptedException e) {
                // 审查 §2.14(round 490):此刻 assistant(含 tool_use)已在 497 行落盘,
                // 若不补 tool_result 就把中断抛出去,磁盘会留下孤儿 tool_use ——
                // 之后这个会话每次请求都因配对不完整被 API 400 拒绝(400 不重试),
                // 会话永久不可恢复。中断要继续上抛(用户确实要求停止),但先补齐配对。
                List<ContentBlock> toolResults = new ArrayList<>();
                for (ContentBlock.ToolUse tu : turn.toolUses()) {
                    toolResults.add(ContentBlock.ToolResult.error(tu.id(), "工具执行被中断(未产出结果)"));
                }
                session.add(new Message(Role.USER, toolResults));
                throw e;
            }
            // R548(P0)：**落盘前必须先消费中断标志**。
            // cancelCurrentTurn() 对工具相位线程 interrupt();而中断标志的消费点原先只有
            // "下一个工具开始前"(executeBatchInner 的边界检查)与"本批结束后的取消收尾"。
            // 当一批里只有一个串行写工具时,两者都执行不到:边界检查没有下一次迭代,
            // 取消收尾则排在本行之后 —— 于是带着中断标志去落盘。此前 Session 的 append
            // 快路径用 FileChannel,中断标志置位时连 size() 都抛 ClosedByInterruptException,
            // 结果是内存已 add、磁盘未写(assistant 的 tool_use 落盘、tool_result 没有),
            // 且标志残留到下一轮,使该线程此后每个 runOnce 都在入口抛"用户中断"。
            // Session 侧已改为不受中断标志影响(RandomAccessFile),这里再做一次消费:
            // 两边都做不是重复,而是"标志不该跨越落盘边界"这条不变量需要两个方向都成立。
            if (cancelRequested) {
                Thread.interrupted();
            }
            session.add(new Message(Role.USER, resultBlocks));
            if (cancelRequested) {
                // R502:工具相位取消 —— 已产出的工具结果已保留落盘(配对完整),
                // 本轮到此为止;停因记 "cancelled",与 provider 相位的 finishCancelledTurn
                // 同口径(取消不是错误,不抛异常、不计失败)。第 8 批起 while 顶部已无
                // cancelRequested=false(只在 runOnce 入口清一次),因此本次检查之后
                // 到达的取消会一直保留到下一轮的检查点,不再被轮次边界抹掉。
                // R505/R548:上面落盘前已经消费过一次,这里再消费是幂等兜底 ——
                // 并行批的收割分支(shutdownBounded 等)仍可能在落盘后补上一个标记。
                Thread.interrupted();
                return finishTurn(new TurnResult(
                        "已取消(工具执行阶段)。已完成的工具结果已保留。",
                        toolTurns, "cancelled",
                        TokenEstimator.statusText(session.messages(), contextLimit)));
            }
        }
    }

    /**
     * 批量执行单轮多个工具调用(FR-17 并行执行,notes/31 D1~D4):
     * - 主线程先逐条裁决权限(deny/ask 交互);ask 条目不入并行批,回退串行询问执行(D4);
     * - 只读工具 / Bash 只读命令 → 虚拟线程并发执行(D1);写工具主线程串行(副作用/mtime 竞争);
     * - 结果按 toolUses 原顺序回填(D2,与官方"id 配对"兼容);单条失败回 is_error 不中断整批(D3)。
     *
     * @param toolUses 本轮模型请求的工具调用,按模型给出的顺序
     * @return 与 toolUses 一一对应的 tool_result 块列表(顺序一致,便于 API 配对)
     * @throws InterruptedException 串行执行的写工具被中断时会保留中断标记并转成 is_error 结果,
     *                              仅在交互询问被中断时才向上抛出
     */
    /**
     * R492(审查 #11):并行批线程池关闭的等待上限(ms)。
     *
     * <p>取值权衡:只读工具在中断后应当很快退出,3 秒足够;真卡死的工具
     * (不可中断的本地 IO / 无超时的子进程)等多久都等不回来,继续等只会把主循环拖住,
     * 而用户此刻按的正是"我想停下来"。
     */
    static final long POOL_SHUTDOWN_WAIT_MS = 3_000;

    /**
     * 有界关闭线程池(审查 #11,round 492)。
     *
     * <p><b>为什么不直接用 {@code try (ExecutorService pool = ...)}</b>:JDK 21 的
     * {@code ExecutorService.close()} 实现是 {@code shutdown()} 之后
     * {@code while (!terminated) awaitTermination(1, DAYS)},并且它捕获
     * {@link InterruptedException} 后只置内部标记、<b>继续等</b>。于是"用户取消 →
     * 丢掉整批未完成工具"这条路径会退化成最长等待一天;单测里表现为挂住,
     * 真实终端里表现为 Ctrl+C 之后毫无反应。
     *
     * <p><b>本方法的行为</b>:立即 {@code shutdownNow()}(虚拟线程会被中断)→
     * 至多等 {@code waitMs} → 拿不回就返回,不把调用方拖住。
     * 中断语义处理:等待期间被中断则记下标记并在返回前恢复,
     * <b>不向调用方抛异常</b> —— 它在 {@code finally} 里执行,
     * 抛出会覆盖掉真正的业务异常(例如取消时的 {@link InterruptedException})。
     *
     * @param pool   待关闭的线程池
     * @param waitMs 最长等待毫秒数
     */
    static void shutdownBounded(ExecutorService pool, long waitMs) {
        pool.shutdownNow();
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(Math.max(0, waitMs));
        boolean interrupted = false;
        try {
            long remaining = Math.max(0, waitMs);
            while (remaining > 0 && !pool.awaitTermination(remaining, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                remaining = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            }
        } catch (InterruptedException e) {
            // 调用方已被中断(取消路径):不抛,只把标记补回去,让它继续向上传播
            interrupted = true;
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private List<ContentBlock> executeBatch(List<ContentBlock.ToolUse> toolUses) throws InterruptedException {
        // R505:登记工具相位线程,cancelCurrentTurn 据此投递中断(Bash 可中断)
        toolPhaseThread = Thread.currentThread();
        try {
            return executeBatchInner(toolUses, new ContentBlock[toolUses.size()]);
        } finally {
            toolPhaseThread = null;
        }
    }

    private List<ContentBlock> executeBatchInner(List<ContentBlock.ToolUse> toolUses,
            ContentBlock[] results) throws InterruptedException {
        int n = toolUses.size();
        List<Integer> parallelIdx = new ArrayList<>();
        List<ContentBlock.ToolUse> parallelUses = new ArrayList<>();
        // 挂账 1:区外只读的"preflight 已问过"一次性标记。跨线程(preflight 主线程 /
        // invoke 主线程或虚拟线程池)→ 并发集合;入库即用即删,批次局部,无跨轮残留。
        Set<String> approvedOutsideReads = java.util.concurrent.ConcurrentHashMap.newKeySet();

        for (int i = 0; i < n; i++) {
            // R502:工具相位的取消检查点(工具边界)。ESC 语义 = 本批到此为止:
            // 不再发起新的 preflight(尤其不再弹 ask 交互)与执行;已执行的结果保留,
            // 未执行的槽位在本方法末尾统一回填取消说明。执行中的单个调用不打断
            // (协作式取消:Write/Edit/Bash 半途中断会留下脏状态或孤儿子进程,风险大于收益;
            // 单个挂死工具仍会等它自己的超时 —— 这条边界在 README 里如实说明)。
            // R505:Bash 例外 —— 见 invokeTool 的中断链路,waitFor 收到打断即级联杀树返回;
            // 边界处消费可能残留的打断标记(取消语义已由 cancelRequested 接管)。
            if (cancelRequested) {
                Thread.interrupted();
                break;
            }
            ContentBlock.ToolUse tu = toolUses.get(i);
            ContentBlock preflight = preflightTool(tu, approvedOutsideReads); // 未注册/deny/ask拒绝 → 直接结果;null = 可执行
            if (preflight != null) {
                results[i] = preflight;
                continue;
            }
            if (isParallelSafe(tu)) {
                parallelIdx.add(i);
                parallelUses.add(tu);
            } else {
                results[i] = invokeTool(tu, approvedOutsideReads); // 写工具/非安全项:主线程串行,保持顺序
            }
        }
        if (!parallelUses.isEmpty()) {
            // 只读工具用虚拟线程池:一次并行批里可能有几十个 Read/Glob/Grep,它们大部分时间阻塞在
            // 文件 IO 与子进程 IO 上。平台线程(默认 ForkJoin/固定池)会被这些阻塞调用占满而拖慢整批,
            // 虚拟线程在阻塞时会自动卸载,批内条数再多也不会耗尽线程;用完即关,不做跨轮复用。
            // R492(审查 #11):刻意不用 try-with-resources —— ExecutorService.close() 在 JDK 21
            // 是 shutdown() 后 awaitTermination(1 天) 的循环。更糟的是它会把首次
            // InterruptedException 自己吞掉(只置内部标记),于是"取消时想把整批丢掉"
            // 反而变成等满一天 —— 报告里"Ctrl+C 也救不回来"就是这个机制。
            // 改成显式 shutdownNow + 有界等待:拿不回来就放弃,保证取消/中断路径立刻返回。
            ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
            try {
                List<java.util.concurrent.Future<ContentBlock>> futures = new ArrayList<>();
                for (ContentBlock.ToolUse tu : parallelUses) {
                    // R502:取消后不再提交新任务(已提交的在收割循环里处理);
                    // R505:顺手消费残留的打断标记(取消语义已由 cancelRequested 接管)
                    if (cancelRequested) {
                        Thread.interrupted();
                        break;
                    }
                    futures.add(pool.submit(() -> invokeTool(tu, approvedOutsideReads)));
                }
                for (int k = 0; k < futures.size(); k++) {
                    // R502:取消后停止等待;finally 的 shutdownBounded 会 shutdownNow,
                    // 在跑的只读工具被中断 —— 它们无跨调用状态,中断安全(与串行写工具不同)
                    if (cancelRequested) {
                        Thread.interrupted();
                        break;
                    }
                    try {
                        // 第 23 批决策(§2.4):不设独立的 future.get 超时。各工具自身有超时,
                        // ESC 会中断本线程打断 get() 并在 finally 里 shutdownNow;强设统一上限
                        // 会误杀 Task/Bash 等合法长任务,保留为已声明的 P3 取舍。
                        results[parallelIdx.get(k)] = futures.get(k).get();
                    } catch (java.util.concurrent.ExecutionException e) {
                        results[parallelIdx.get(k)] = ContentBlock.ToolResult.error(
                                parallelUses.get(k).id(), "工具执行出错: " + rootMessage(e));
                    } catch (InterruptedException e) {
                        if (cancelRequested) {
                            // R505:ESC 打断了收割等待(future.get 是可中断点)——
                            // 按取消语义收口:消费打断标记,跳出循环,在跑的并行工具
                            // 由 finally 的 shutdownNow 中断,剩余槽位走末尾回填。
                            // 不走"被中断"上抛路径,与串行相位的取消口径保持一致。
                            Thread.interrupted();
                            break;
                        }
                        // Future.get() 被中断时会清掉中断标记,必须在这里补回来,
                        // 否则上层"是否该停止"的判断会丢信号(审查 §2.14)。
                        // 孤儿 tool_use 的回填在 runOnce 的调用点做 —— 本方法抛异常后
                        // 收集到的结果反正也用不上,在那里补才真正落盘。
                        Thread.currentThread().interrupt();
                        throw e;
                    }
                }
            } finally {
                shutdownBounded(pool, POOL_SHUTDOWN_WAIT_MS);
            }
        }
        List<ContentBlock> ordered = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            // R502:取消路径的槽位回填 —— tool_use/tool_result 配对必须完整(否则下一轮
            // 请求被 API 400 拒、会话永久卡死),已执行的结果原样保留,"部分输出保留"成立。
            // 正常路径下 results[i] 不会为 null,这里同时充当防御性兜底。
            if (results[i] == null) {
                results[i] = ContentBlock.ToolResult.error(toolUses.get(i).id(),
                        cancelRequested ? "本轮已取消(ESC),该工具未执行。" : "工具未执行。");
            }
            ordered.add(results[i]);
        }
        return ordered;
    }

    /**
     * 带路径参数的工具 → 入参字段名(挂账 1 机制收口,R523)。
     *
     * <p>preflight 按这张表计算真实的 {@code insideCwd} 传给 {@link PermissionGate#check}:
     * 此前该参数硬编码 {@code true}("由工具自己判定"),后果是 ——
     * ① SANDBOX / plan 模式把"区外只读"当"区内只读"放行(沙箱语义漏底);
     * ② 默认模式的区外读绕过 preflight 询问,只依赖 ReadTool 在执行期自己再问一次;
     * ③ 新增只读路径工具一旦忘记执行期自检,就是一条无声的越界读通道。
     * 收口后:裁决所需的事实(in cwd 内?)由 preflight 统一计算,不再外派给各工具。
     *
     * <p>与工具 spec 的一致性由架构测试钉住(声明了 file_path/path 的 spec 必须登记于此,
     * 见 {@code PathToolMechanismArchTest});新增路径工具忘了登记会在 CI 变红。
     * 公开可见性仅供该测试与审查对照,生产代码只在本类内使用。
     */
    public static final java.util.Map<String, String> PATH_PARAM_FIELDS = java.util.Map.of(
            "Read", "file_path", "Write", "file_path", "Edit", "file_path",
            "Glob", "path", "Grep", "path", "RepoMap", "path");

    /**
     * 计算该调用路径参数的真实 insideCwd(挂账 1)。
     *
     * <p>非路径工具、缺参、非法路径一律返回 true:不越权预判,由工具自身按解析结果报错
     * (也让非路径工具的裁决语义与收口前完全一致)。Glob/Grep/RepoMap 的 {@code path}
     * 缺省为 {@code "."}(必然在内)。
     */
    private boolean pathInsideCwd(String toolName, JsonNode input) {
        String field = PATH_PARAM_FIELDS.get(toolName);
        if (field == null) {
            return true;
        }
        String value = input.path(field).asText(null);
        if (value == null || value.isBlank()) {
            return true;
        }
        try {
            Path raw = Path.of(value);
            return PathSafety.isInside(cwd, raw.isAbsolute() ? raw : cwd.resolve(raw));
        } catch (InvalidPathException e) {
            return true;
        }
    }

    /**
     * 执行前裁决(ADR-003):未注册 → 错误;deny → 错误;ask → 交互(approver),拒绝 → 错误。
     *
     * <p>为什么在主线程逐条裁决而不放进并发批:ask 需要向用户提问,终端交互本身不可并发
     * (两个提示同时打出来用户没法回答),所以 ask 的条目天然走串行路径。
     *
     * <p>挂账 1(R523):路径工具的 insideCwd 在此计算真值;区外只读被批准后打一次性标记
     * ({@code approvedOutsideReads}),执行期工具的再次申请复用该结论,不二次弹问。
     *
     * @param toolUse             待执行的工具调用
     * @param approvedOutsideReads 本批"区外只读已获批准"的一次性标记集(preflight 写、invoke 消费)
     * @return 直接结论(错误结果)或 null(= 通过裁决,进入 invoke)
     */
    private ContentBlock preflightTool(ContentBlock.ToolUse toolUse, Set<String> approvedOutsideReads) {
        Tool tool = tools.get(toolUse.name());
        if (tool == null) {
            observer.onToolStartWithId(toolUse.name(), toolUse.id(), toolUse.input());
            observer.onToolEnd(toolUse.name(), toolUse.id(), false, "未注册的工具");
            // 空工具提示(notes/74 D1):列出可用工具帮用户纠正
            String available = tools.specs().stream()
                    .map(ToolSpec::name).reduce((a, b) -> a + ", " + b).orElse("");
            return ContentBlock.ToolResult.error(toolUse.id(),
                    "未知工具: " + toolUse.name() + "(未注册)。可用工具: " + available);
        }
        String primary = primaryValue(toolUse.name(), toolUse.input());
        boolean insideCwd = pathInsideCwd(toolUse.name(), toolUse.input());
        PermissionGate.Verdict verdict = gate.check(toolUse.name(), primary, tool.spec().readOnly(), insideCwd, cwd);
        if (verdict == PermissionGate.Verdict.DENIED) {
            observer.onToolStartWithId(toolUse.name(), toolUse.id(), toolUse.input());
            observer.onToolEnd(toolUse.name(), toolUse.id(), false, "被权限策略拒绝");
            return ContentBlock.ToolResult.error(toolUse.id(),
                    "权限拒绝:被权限策略拒绝(deny 规则 / plan 模式 / sandbox 模式之一;可用 /status 查看当前模式)。");
        }
        if (verdict == PermissionGate.Verdict.ASK) {
            Approver.PermissionChoice choice = approveWithMemory(tool, toolUse.name(), primary, toolUse.input());
            if (choice == Approver.PermissionChoice.DENY) {
                observer.onToolStartWithId(toolUse.name(), toolUse.id(), toolUse.input());
                observer.onToolEnd(toolUse.name(), toolUse.id(), false, "用户拒绝");
                return ContentBlock.ToolResult.error(toolUse.id(), "用户拒绝了该操作。请换一种不越权的方式。");
            }
            // 挂账 1:区外只读的 preflight 询问已代表本次调用获得用户授权 ——
            // 打一次性标记,让执行期(ReadTool)的动态询问复用结论而不是二次弹问
            if (!insideCwd && tool.spec().readOnly()) {
                approvedOutsideReads.add(toolUse.id());
            }
        }
        return null;
    }

    /**
     * 并行安全判定(notes/31 D1):决定某个 tool_use 能否放进并发批。
     *
     * <p>判据只有一个核心信号 —— {@code tool.spec().readOnly()}:
     * 只读工具(Read/Glob/Grep 等)天然无副作用,可安全并发;其余工具默认串行。
     * 唯一的例外是 {@code Bash}:它的 spec 标记为非只读(可能写文件),但对明显只读的命令
     * (ls/cat/git status 等,见 {@link PermissionGate#isReadOnlyCommand})仍放行并发,
     * 否则一次"批量查看"会退化成串行,latency 显著变差。
     *
     * @param toolUse 待判定的工具调用块
     * @return true = 可与其他只读调用并发执行;false = 必须主线程串行(含未注册工具)
     */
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
            return PermissionGate.isReadOnlyCommand(primary == null ? "" : primary, cwd);
        }
        return false;
    }

    /**
     * 执行单个工具调用(裁决已通过);工具运行期再次申请的权限走 gate + approver 回调(notes/13 D5)。
     *
     * <p>契约:任何失败都不抛给调用方,而是转成 {@code is_error} 的 tool_result —— 单条工具失败不应
     * 打断整批或整轮循环(FR-21/notes/31 D3)。注意本方法可能运行在虚拟线程上(见
     * {@code executeBatch}),因此 {@code observer} 与 {@code fileState} 的并发访问是实现方的责任。
     *
     * @param toolUse 已通过 preflightTool 裁决的工具调用
     * @param approvedOutsideReads 本批"区外只读已获批准"的一次性标记(preflight 写;这里消费即删)
     * @return 成功或失败的 tool_result 块,始终与 toolUse.id() 配对
     */
    private ContentBlock invokeTool(ContentBlock.ToolUse toolUse, Set<String> approvedOutsideReads) {
        Tool tool = tools.get(toolUse.name());
        // R512(审查 §4.5):前置回调的失败也要走"任何失败都转 is_error"的契约。
        // 此前这两行在 try 之外,而 assistant(tool_use) 早已落盘 —— 回调一旦抛未检查异常,
        // 就穿透 invokeTool 炸掉整轮,留下没有配对结果的孤儿 tool_use,下一次请求必 400
        // 且不可重试(与 notes/336、round 400 同源的"会话永久卡死"形态)。
        try {
            observer.onToolStartWithId(toolUse.name(), toolUse.id(), toolUse.input());
            // PreToolUse hook(notes/370,阶段十 G54):权限裁决之后的最后一道闸——
            // hook 只能加限制(阻断),永远不能放行,被注入的 hook 不可能变成权限门的后门
            dev.jclaudecode.tool.Hooks.Block block = hooks.preToolUse(toolUse.name(), toolUse.input());
            if (block != null) {
                String reason = block.reason();
                observer.onToolEnd(toolUse.name(), toolUse.id(), false, "被 PreToolUse hook 阻断: " + reason);
                return ContentBlock.ToolResult.error(toolUse.id(),
                        "被 PreToolUse hook 阻断: " + reason
                                + "(hooks 配置于 settings.json 的 hooks.PreToolUse)");
            }
        } catch (RuntimeException e) {
            // 回调自身可能有 bug;再调一次 onToolEnd 只为让 UI 收尾,但它也可能同样抛 —— 故再兜一层,
            // 且不能让它掩盖真正的失败原因(孤儿 tool_use 比少一条 UI 提示严重得多)。
            try {
                observer.onToolEnd(toolUse.name(), toolUse.id(), false, "前置回调异常");
            } catch (RuntimeException ignored) {
                // 观察者坏了就跳过,不反悔结论
            }
            return ContentBlock.ToolResult.error(toolUse.id(), "工具前置回调失败: "
                    + e.getClass().getSimpleName()
                    + (e.getMessage() == null ? "" : ": " + e.getMessage()));
        }
        // PostToolUse 的成败与预览用局部状态收集,finally 统一触发(覆盖全部出口)
        boolean success = false;
        String outcome = "执行被中断";
        try {
            ToolContext toolContext = new ToolContext(cwd, fileState,
                    (toolName, toolInput, reason) -> {
                        String pv = primaryValue(toolName, toolInput);
                        // R538:5 参带 cwd —— 此前用丢 cwd 的 4 参重载,Bash 只读豁免在
                        // 这条动态路径上不做符号链接/junction 真实路径解析,与 preflight
                        // 主路径口径不一致(第 1 批 review P4 挂账,给未来埋的雷)
                        PermissionGate.Verdict dynamic = gate.check(toolName, pv, tool.spec().readOnly(), false, cwd);
                        if (dynamic == PermissionGate.Verdict.ALLOWED) {
                            return true;
                        }
                        if (dynamic == PermissionGate.Verdict.DENIED) {
                            return false;
                        }
                        // 挂账 1:preflight 已就本次区外只读调用问过用户(一次性标记)→ 复用结论,
                        // 不再重复弹问;消费即删,工具若再次申请则走正常询问。
                        // set 是并发集合(可能运行在虚拟线程上),remove 的原子性保证只消费一次。
                        if (tool.spec().readOnly() && approvedOutsideReads.remove(toolUse.id())) {
                            return true;
                        }
                        return approver.choose(tool.spec(), toolInput) != Approver.PermissionChoice.DENY;
                    },
                    checkpoints);
            // 耗时统计(notes/54 D1):invoke 前后 nanoTime 差值
            lastToolDurationMs = 0;
            long t0 = System.nanoTime();
            ToolResult result = tool.invoke(toolContext, toolUse.input());
            lastToolDurationMs = (System.nanoTime() - t0) / 1_000_000;
            // 子目录约定按需注入(notes/366,阶段十 G55):Read 触达子目录文件时,
            // 把该目录链上尚未注入的 JCC.md 追加进 system 动态段(成功路径才触发)
            if (ReadTool.NAME.equals(toolUse.name())) {
                discoverConventions(toolUse.input());
            }
            // 审查批次 7 严重 1:先固定 success/outcome,再通知观察者。
            // 旧顺序把 observer.onToolEnd 放在赋值之前,一旦 UI 回调抛异常,
            // 就会落进下面的 catch(RuntimeException) —— 那会把**已成功**的工具调用
            // 改写成 error 结果回给模型,并让 PostToolUse hook 收到 success=false,
            // 模型据此重试,造成重复副作用。观察者是旁路,不得改写工具结果。
            success = true;
            outcome = preview(result.content());
            notifyToolEnd(observer, toolUse, true, outcome, t0);
            return ContentBlock.ToolResult.ok(toolUse.id(), result.content());
        } catch (InterruptedException e) {
            // 并行批/Ctrl+C:恢复中断标记,以 is_error 回模型,不中断整批(notes/31 D3)
            Thread.currentThread().interrupt();
            outcome = "执行被中断";
            notifyToolEnd(observer, toolUse, false, outcome, 0L);
            return ContentBlock.ToolResult.error(toolUse.id(), "工具执行被中断。");
        } catch (ToolException e) {
            outcome = e.getMessage();
            notifyToolEnd(observer, toolUse, false, outcome, 0L);
            return ContentBlock.ToolResult.error(toolUse.id(), e.getMessage());
        } catch (IOException e) {
            outcome = "工具执行出错: " + e.getMessage();
            notifyToolEnd(observer, toolUse, false, outcome, 0L);
            return ContentBlock.ToolResult.error(toolUse.id(), outcome);
        } catch (RuntimeException e) {
            // 未检查异常兜底(round 400,外部 review P2):工具是自己写的,但 MCP 包装工具、
            // 子代理工具都可能抛 NPE/IllegalState 这类运行时异常。此前它们会直接穿透
            // invokeTool → 炸掉整个回合,而 assistant 消息已带 tool_use 落盘、没有配对结果,
            // 于是下一次请求必 400 且不可重试——正是 notes/336 修的那类"会话永久卡死"。
            // 这里与 IOException 同口径转成 is_error 结果回给模型,让循环继续而不是崩掉。
            outcome = "工具执行内部错误: " + e.getClass().getSimpleName()
                    + (e.getMessage() == null ? "" : ": " + e.getMessage());
            notifyToolEnd(observer, toolUse, false, outcome, 0L);
            return ContentBlock.ToolResult.error(toolUse.id(), outcome);
        } finally {
            // PostToolUse hook(notes/370,阶段十 G54):无论成败都触发;其失败只告警,
            // 不反悔工具结果(hooks 只能加限制,PostToolUse 天然没有放行语义)
            try {
                hooks.postToolUse(toolUse.name(), toolUse.id(), success, outcome);
            } catch (RuntimeException ignore) {
                // hook 执行器已自兜底;这里的防御是防止任何残余异常穿透炸回合
            }
        }
    }

    /**
     * 通知观察者"工具已结束"(审查批次 7 严重 1 修复)。
     *
     * <p>观察者是<b>旁路</b>:UI 渲染、headless 事件输出、遥测。它抛出的异常绝不能
     * 改变工具结果 —— 否则一次 TUI 绘制 bug 就会把成功的工具调用报成失败回给模型,
     * 模型据此重试,造成重复副作用。{@link ToolObserver} 的 Javadoc 已要求实现方
     * "不抛异常",但把正确性只寄托在约定上不够,这里再加一道调用侧兜底。
     *
     * <p>{@code t0 > 0} 时附带耗时回调(非执行路径传 0,只发基础回调)。
     */
    private static void notifyToolEnd(ToolObserver observer, ContentBlock.ToolUse toolUse,
                                       boolean ok, String outcome, long t0) {
        try {
            observer.onToolEnd(toolUse.name(), toolUse.id(), ok, outcome);
            if (t0 > 0) {
                observer.onToolEndDuration(toolUse.name(), toolUse.id(), ok, outcome,
                        formatDuration(System.nanoTime() - t0));
            }
        } catch (RuntimeException ignore) {
            // 旁路失败不影响主流程;工具结果已在此之前确定
        }
    }

    /**
     * R456(G84):组装"被取消"的回合结果。已产出的部分文本作为纯文本 assistant 消息
     * 落盘(下一轮请求合法携带);无输出时不落任何消息。停因记 {@code "cancelled"}。
     * 反向约定:取消**不是错误**——不抛异常、不计失败,与 headless 的 130(中断)语义正交。
     */
    private TurnResult finishCancelledTurn(DeltaTrackingListener tracked, int toolTurns) {
        String partial = tracked == null ? "" : tracked.textSoFar.toString();
        if (!partial.isBlank()) {
            try {
                session.add(Message.assistant(java.util.List.of(new ContentBlock.Text(partial))));
                partial = partial + "\n\n[已由用户取消,以上为已生成的部分输出]";
            } catch (IOException ioFailed) {
                // 部分输出保留失败(落盘 IO 异常):如实告知,不吞
                partial = partial + "\n\n[已由用户取消;部分输出保留失败: "
                        + ioFailed.getMessage() + "]";
            }
        } else {
            partial = "已取消(本轮尚未产生输出)。";
        }
        return new TurnResult(partial, toolTurns, "cancelled",
                TokenEstimator.statusText(session.messages(), contextLimit));
    }

    /**
     * Stop hook 出口(notes/370,阶段十 G54):runOnce 的三个正常出口(正常结束/
     * max_turns/预算熔断)统一经过这里触发 Stop 事件。异常路径不经过——
     * 异常本身已是需要人看的信号,不再叠加 hook 输出。
     *
     * <p>hook 自身的失败在 {@code Hooks} 内部已降级为警告;这里的 catch 是最后一道
     * 防御,保证 Stop 事件在任何情况下都不改变本轮结果。
     *
     * @param result 本轮结果
     * @return 原样返回的结果
     */
    private TurnResult finishTurn(TurnResult result) {
        try {
            hooks.stop(result.stopReason());
        } catch (RuntimeException ignore) {
            // Stop hook 不改变本轮结果
        }
        return result;
    }

    /** 组装带图片附件的 user 消息:文本在前、图片在后(与两家 content 顺序语义一致)。 */
    private static Message userMessageWithImages(String userText, List<ContentBlock.Image> images) {
        List<ContentBlock> blocks = new ArrayList<>();
        blocks.add(new ContentBlock.Text(userText));
        blocks.addAll(images);
        return new Message(Role.USER, blocks);
    }

    /**
     * 子目录约定发现(notes/366,阶段十 G55):Read 成功触达 cwd 内文件时,
     * 把其目录链上尚未注入的 JCC.md 追加进 system 动态段。
     *
     * <p>线程安全(审查 §2.10 修正):并行批里多个 Read 会同时调用本方法,而
     * {@code seen} 集合的更新发生在 {@code subdirectorySection} 内部、在锁外 ——
     * 因此 {@code injectedConventions} 用的是并发集合(见字段注释)。
     * {@code dynamicLock} 只负责保护下面 dynamicSystem 的追加不被交叉写坏。
     * 注入失败(读文件 IO 异常)被 {@code ProjectContext} 内部吞掉并给出占位说明,
     * 不影响工具结果。
     *
     * @param input Read 工具的入参(取 file_path)
     */
    private void discoverConventions(com.fasterxml.jackson.databind.JsonNode input) {
        String raw = input.path("file_path").asText("");
        if (raw.isBlank()) {
            return;
        }
        try {
            Path touched = dev.jclaudecode.tool.PathSafety.resolve(cwd, raw);
            String section = dev.jclaudecode.cli.ProjectContext.subdirectorySectionTrusted(
                    cwd, touched, injectedConventions);
            if (section != null) {
                synchronized (dynamicLock) {
                    if (dynamicSystem.length() > 0) {
                        dynamicSystem.append("\n\n");
                    }
                    dynamicSystem.append(section);
                }
            }
        } catch (dev.jclaudecode.tool.ToolException | RuntimeException e) {
            // 约定发现是锦上添花:路径解析失败等任何异常都不影响工具结果本身
        }
    }

    /**
     * 请求前压缩检查(FR-07b):超过有效窗口(contextLimit - buffer)→ 先试微压缩视图(免费),
     * 仍超 → 全量 LLM 压缩。微压缩视图仅用于本次请求不落盘;全量压缩会改写会话。
     *
     * <p>为什么先试微压缩:它不花钱也不需要网络,且能保住完整历史(会话不被改写)。
     * 只有当"清掉旧工具输出后仍放不下"时,才值得付出一次 LLM 总结的代价。
     *
     * @return 规范化后可直接发给 API 的消息列表
     * @throws IOException          全量压缩过程中会话落盘失败
     * @throws InterruptedException 全量压缩的总结调用被中断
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
        hooks.preCompact("auto:context-limit");
        // 审查修复:必须调带指示重载 fullCompactNow(null) 而不是无参 fullCompactNow()——
        // 无参重载内部会再触发一次 preCompact("manual"),导致自动压缩路径 PreCompact hook
        // 触发两次、且第二次的 reason 误标为 manual(副作用类 hook 会被执行两遍)。
        fullCompactNow(null); // 全量 LLM 压缩;LLM 失败时内部跳过,继续用原消息(notes/12 §1.5)
        return normalizeMessages(session.messages());
    }

    /**
     * 手动({@code /compact},FR-31)或自动触发一次全量 LLM 摘要压缩。
     *
     * <p>本方法不自行判断是否需要压缩 —— 调用即尝试。以下几种情况返回 null 且会话保持原样:
     * 历史短到没有可压缩内容、总结模型调用失败、摘要为空、或压缩结果落盘失败。
     * 也就是说调用方无需为"压不动"写兜底逻辑。
     *
     * @return 压缩成功时返回统计(before/after token + 摘要);无需压缩或任一步失败时返回 null
     * @throws InterruptedException 总结模型调用期间线程被中断(尊重用户中断,不上吞)
     */
    public CompactStats fullCompactNow() throws InterruptedException {
        hooks.preCompact("manual");
        return fullCompactNow(null);
    }

    /**
     * 带自定义指示的压缩(notes/383,阶段十一 G71):{@code /compact <指示>} 透传到这里,
     * 指示只影响本次摘要的侧重,不改变压缩的边界与保留策略。
     *
     * @param extraInstruction 额外要求;null/空白 = 与旧行为逐字一致
     */
    public CompactStats fullCompactNow(String extraInstruction) throws InterruptedException {
        // 压缩前估算(notes/44 D1):全量消息;记录压缩前摘要首行(notes/80 D2)
        int beforeTokens = TokenEstimator.estimate(session.messages());
        String beforeSummary = preview(session.systemSummary());
        var result = AutoCompactor.compact(session, provider, compactKeepTokens, compactSummaryMaxTokens,
                extraInstruction);
        if (result.isEmpty()) {
            return null;
        }
        var r = result.get();
        // 压缩后估算:compact 已把 session.messages() 换成保留子集
        int afterTokens = TokenEstimator.estimate(session.messages());
        observer.onCompaction(preview(r.summary()), r.preservedMessages());
        return new CompactStats(beforeTokens, afterTokens, r.summary(), beforeSummary);
    }

    /** 压缩前后 token 统计(notes/44 D2/D3):before 全量,after 保留,summary 摘要文本。 */
    public record CompactStats(int beforeTokens, int afterTokens, String summary, String beforeSummary) {

        /** 节省百分比(0~100;before=0 时返回 0 防除零)。 */
        public int savedPct() {
            if (beforeTokens <= 0) {
                return 0;
            }
            return Math.round((1f - (float) afterTokens / beforeTokens) * 100);
        }
    }

    /**
     * 工具过滤(notes/49 D1~D3):工具总数 ≤ 阈值时全量发送(现状不变);
     * 超过阈值时只保留核心工具(Bash/Read/Edit/Write/Glob/Grep/ToolSearch),
     * 其余靠 ToolSearch 按需发现。阈值可通过 JCC_MAX_DIRECT_TOOLS 覆盖。
     *
     * <p>会话级缓存(notes/205 D2,round 268):按注册表版本号失效——每轮请求都会调本方法,
     * specs() 全量遍历+过滤在工具多时有可测开销;版本号不一致(如 connectMcp 运行期注册)才重算。
     *
     * @return 发给 Provider 的工具 spec 列表
     */
    List<ToolSpec> resolveTools() {
        long registryVersion = tools.version();
        if (cachedTools != null && cacheVersion == registryVersion) {
            return cachedTools;
        }
        List<ToolSpec> all = tools.specs();
        int limit = maxDirectTools();
        List<ToolSpec> result = all.size() <= limit ? all
                // 超阈值:只保留核心工具(notes/49 D2)
                : all.stream().filter(s -> CORE_TOOLS.contains(s.name())).toList();
        cachedTools = result;
        cacheVersion = registryVersion;
        return result;
    }

    /** resolveTools 会话级缓存(notes/205 D2):上次结果与对应的注册表版本号。 */
    private List<ToolSpec> cachedTools;
    private long cacheVersion = -1;

    /** 核心工具名集(notes/49 D2):延迟加载时始终发送的工具。 */
    private static final java.util.Set<String> CORE_TOOLS = java.util.Set.of(
            "Bash", "Read", "Edit", "Write", "Glob", "Grep", "ToolSearch");

    /**
     * Listener 装饰器:记录是否已产出过非空文本增量(实测缺陷修复)。
     * AgentLoop 的重试判定用它区分"请求还没吐字就失败"(可安全重试)与
     * "流中途断开、终端已有前半段输出"(重试会重复输出,必须放弃)。
     *
     * <p>B2:无论外部 listener 是否为 null 都构造本装饰器 —— delegate 可为 noop,
     * 但 {@link #isCancelled()} 的轮询链路始终存在,取消不再依赖 UI 增量回调。
     */
    /**
     * R456(G84):取消请求标志。由 TUI 的取消键(ESC)在 worker 线程运行中置位,
     * provider 读循环经 listener.isCancelled() 轮询;runOnce 开头清零。
     */
    private volatile boolean cancelRequested;

    /**
     * R505:工具相位执行线程。executeBatch 进入时登记、退出时清空;
     * {@link #cancelCurrentTurn()} 据此把中断信号送达正在阻塞的工具调用
     * (Bash 的 {@code waitFor} 是可中断点,收到后级联杀树并返回取消结果)。
     */
    private volatile Thread toolPhaseThread;

    /**
     * 请求取消当前正在运行的一轮(R456);不在运行中时调用无副作用(下一轮开头会清零)。
     *
     * <p>R505:工具执行相位时额外 interrupt 执行线程 —— 只有可中断的阻塞点
     * (Bash waitFor、并行收割的 future.get)会感知;文件 IO 类工具(Edit/Write)
     * 不响应中断,由工具边界的检查点收口。中断标记的消费约定见 executeBatch
     * 各检查点与 runOnce 的取消收尾(用 {@code Thread.interrupted()} 消费,
     * 避免污染下一轮顶部的 isInterrupted 检查)。
     */
    public void cancelCurrentTurn() {
        cancelRequested = true;
        Thread t = toolPhaseThread;
        if (t != null) {
            t.interrupt();
        }
    }

    /** 供测试注入的取消检查接缝。 */
    boolean isCancelRequested() {
        return cancelRequested;
    }

    private static final class DeltaTrackingListener implements ChatProvider.Listener {
        private final ChatProvider.Listener delegate;
        private final java.util.function.BooleanSupplier cancelled;
        /** 是否已收到过非空 {@code onTextDelta}。 */
        boolean streamedAnyDelta;
        /** R456:已收到的文本累积(取消时用于保留部分输出)。 */
        final StringBuilder textSoFar = new StringBuilder();

        DeltaTrackingListener(ChatProvider.Listener delegate, java.util.function.BooleanSupplier cancelled) {
            this.delegate = delegate;
            this.cancelled = cancelled;
        }

        @Override
        public void onTextDelta(String text) {
            if (text != null && !text.isEmpty()) {
                streamedAnyDelta = true;
                textSoFar.append(text);
            }
            delegate.onTextDelta(text);
        }

        @Override
        public void onTurnFinished(AssistantTurn turn) {
            delegate.onTurnFinished(turn);
        }

        @Override
        public boolean isCancelled() {
            return cancelled.getAsBoolean();
        }
    }

    /** 最大直发工具数(notes/49 D1);env 可覆盖,默认 50。 */
    static int maxDirectTools() {
        String env = System.getenv("JCC_MAX_DIRECT_TOOLS");
        if (env != null && !env.isBlank()) {
            try {
                return Integer.parseInt(env.strip());
            } catch (NumberFormatException ignored) {
            }
        }
        return 50;
    }

    /**
     * 摘要前置 system(notes/12 §2 D5:Claude Code 权威做法);无压缩记录时原样返回。
     *
     * <p>摘要放在 system 最前面而不是塞进消息历史:摘要是对"已被丢弃的历史"的说明,
     * 混进对话会破坏 user/assistant 交替,也会在下一轮压缩时被重复总结。
     *
     * <p>动态段(notes/366,阶段十 G55):运行中发现的子目录 JCC.md 约定追加在末尾——
     * 约定是"对后续工作的要求",放尾部离工具调用最近;空动态段时输出与改造前
     * <u>逐字一致</u>(不破坏既有测试与缓存前缀)。
     *
     * @return 本次请求使用的完整 system 文本
     */
    private String resolveSystem() {
        String summaryBlock = session.systemSummary();
        String dynamic;
        synchronized (dynamicLock) {
            dynamic = dynamicSystem.toString();
        }
        if (summaryBlock == null) {
            return dynamic.isEmpty() ? systemPrompt : systemPrompt + "\n\n" + dynamic;
        }
        return "以下是早期对话被压缩后的上下文摘要,供参考(详细内容已不在上下文中):\n\n"
                + summaryBlock + "\n\n------------------------------\n\n" + systemPrompt
                + (dynamic.isEmpty() ? "" : "\n\n" + dynamic);
    }

    /**
     * 提取 ExecutionException 根因消息(并行批中某工具抛未检查异常时,notes/31 D3)。
     *
     * <p>为什么一路剥到最内层:并发执行会把工具的原始异常包成 ExecutionException,
     * 直接取 message 得到的只是包装类的类名,对模型排查毫无帮助。
     *
     * @param e 异常链起点
     * @return 最内层异常的消息;消息为空时退化为异常类名
     */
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
     *
     * @param tool     触发询问的工具(用于读取只读标记等契约信息)
     * @param toolName 工具名
     * @param primary  权限规则主值(Bash=命令,文件类=路径);可为 null
     * @param input    模型给出的原始入参,交给 approver 展示
     * @return 用户的选择;副作用(写入会话规则/项目设置)已在本方法内完成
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

    /**
     * 规则形态 {@code <Tool>(exact)}:primary 为空时退化为整工具匹配。
     *
     * @param toolName 工具名
     * @param primary  规则主值;null 或空白表示不限定具体目标
     * @return 形如 {@code Bash(git status)} 或 {@code Read} 的规则串
     */
    private static String ruleFor(String toolName, String primary) {
        return primary == null || primary.isBlank() ? toolName : toolName + "(" + primary + ")";
    }
    /**
     * 把工具结果压成一行预览(折叠换行并截断到 80 字符),供 observer 展示。
     *
     * @param content 工具输出原文;可为 null
     * @return 单行预览文本;content 为 null 时返回空串
     */
    private static String preview(String content) {
        if (content == null) {
            return "";
        }
        String flat = content.replace('\n', ' ').strip();
        // R542(P2-4 同形)：预览截断也不拆代理对
        return flat.length() <= 80 ? flat : TruncateService.safeCut(flat, 80) + "…";
    }

    /**
     * 消息规范化(notes/05 §2.1 的简化版):合并相邻同角色消息,
     * 不修改会话本身 —— 规范化只是"发出去之前的形状修正",会话里保留原始的分条消息,
     * 这样压缩、恢复与审计看到的仍是真实对话流。
     *
     * @param messages 原始消息列表
     * @return 相邻同角色已合并、空消息已剔除的新列表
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
            if (last.role() == message.role() && !isToolResultUser(last)) {
                List<ContentBlock> merged = new ArrayList<>(last.content());
                merged.addAll(message.content());
                normalized.set(normalized.size() - 1, new Message(last.role(), merged));
            } else {
                normalized.add(message);
            }
        }
        return normalized;
    }

    /**
     * 该 user 消息是否含 ToolResult 块。含则绝不与相邻 user 消息合并 ——
     * R517 整体审查发现:steer 插话以 user 文本缀在上一轮 user(tool_results) 之后时,
     * 旧实现会把两者合并成一条混合 content 的 user 消息,稀释 Anthropic 对
     * tool_use 与 tool_result 相邻配对的严格语义(极端下 400),且 OpenAI 端整条被标成
     * role:user 而非 role:tool,造成双 Provider 的静默差异。tool_results 必须保持独立消息。
     */
    private static boolean isToolResultUser(Message message) {
        if (message.role() != dev.jclaudecode.model.Role.USER) {
            return false;
        }
        for (ContentBlock block : message.content()) {
            if (block instanceof ContentBlock.ToolResult) {
                return true;
            }
        }
        return false;
    }

    /**
     * 拼接 assistant 消息中的全部文本块(最终答复)。"
     *
     * @param blocks 本轮内容块
     * @return 所有 text 块拼接的结果;不含思考块与工具调用,无文本时为空串
     */
    static String textOf(List<ContentBlock> blocks) {
        StringBuilder text = new StringBuilder();
        for (ContentBlock block : blocks) {
            if (block instanceof ContentBlock.Text t) {
                text.append(t.text());
            }
        }
        return text.toString();
    }

    /**
     * 权限规则匹配用主值(Bash=命令;文件类=路径)。
     *
     * <p>只有内置工具有主值:MCP 工具与未知工具返回 null,规则退化为整工具匹配
     * (见 {@code ruleFor}),即"允许/拒绝这个工具的一切调用"。
     *
     * @param toolName 工具名
     * @param input    模型给出的原始入参
     * @return 用于权限匹配的主值;无对应主值或字段缺失时为 null
     */
    private static String primaryValue(String toolName, JsonNode input) {
        return switch (toolName) {
            case "Bash" -> input.path("command").asText(null);
            case "Read", "Write", "Edit" -> input.path("file_path").asText(null);
            // R541(P2-7)：RepoMap 在 PATH_PARAM_FIELDS（insideCwd 真值）里有，但本表缺失
            // → 主值 null → 带参规则（RepoMap(src)）永远不命中，目录级 deny/allow 对该工具整体失效。
            case "Glob", "Grep", "RepoMap" -> input.path("path").asText(null);
            default -> null;
        };
    }
}
