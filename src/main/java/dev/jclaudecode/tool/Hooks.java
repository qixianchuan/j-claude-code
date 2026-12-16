package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 生命周期 hooks 执行器(notes/370,阶段十 G54;学自 Claude Code hooks 与 Codex hooks):
 * 配置在 settings.json 的 shell 命令,在 agent 生命周期检查点必然触发——模型可能忘,
 * 配置了就不会漏("每次编辑后跑 lint"这类确定性自动化的唯一可靠挂点)。
 *
 * <p><b>事件集(v1)</b>:PreToolUse(可阻断)/ PostToolUse / Stop,全部在 AgentLoop
 * 一处接入,REPL/TUI/headless 三形态行为一致。UserPromptSubmit 因会分裂 UI 口径而
 * 裁剪(候选池,notes/369 §2)。
 *
 * <p><b>契约</b>:事件上下文以 JSON 从 stdin 注入;**exit 2 = 阻断**(stderr 为理由),
 * exit 0 = 放行,其它非零 = 警告放行——hook 自身出错不能卡死 agent 工作。
 *
 * <p><b>安全性质(刻意)</b>:hooks 只能**加限制**,永远不能**放行**——调用方把
 * PreToolUse 放在权限裁决之后,被提示注入的 hook 不可能变成权限门的后门。
 *
 * <p><b>尽力而为</b>:hook 启动失败/超时/崩溃一律警告+继续,绝不炸主循环
 * (与 invokeTool 的 RuntimeException 兜底同纪律,notes/340)。
 */
public final class Hooks {

    /** 单条 hook 的执行结果;exitCode -1 表示未执行(启动失败/超时)。 */
    public record Result(int exitCode, String stdout, String stderr) {
    }

    /** PreToolUse 的阻断裁决;null 表示放行。 */
    public record Block(String reason) {
    }

    /**
     * 进程启动接缝(测试注入):生产实现走平台 shell,测试用 lambda 捕获命令与 stdin。
     * 与 {@link ToolContext.PermissionAsker} 同款函数式接缝模式。
     */
    @FunctionalInterface
    public interface ProcessStarter {
        Result start(String command, String stdinJson);
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();
    /** hook 超时默认值:lint 类命令秒级足够;更慢的请显式调 JCC_HOOK_TIMEOUT_MS。 */
    static final long DEFAULT_TIMEOUT_MS = 10_000;

    /**
     * hook 输出捕获上限(字符,与 {@code TruncateService.DEFAULT_MAX_CHARS} 同量级):
     * stdout 会拼进用户输入(UserPromptSubmit 附加上下文)、stderr 进告警,输出无界会打爆内存与 prompt
     * (第 14 批,OPEN-ITEMS §2.23)。
     */
    static final int MAX_OUTPUT_CHARS = 30_000;

    /** 输出超限截断时附在捕获文本末尾的提示(首行/首段语义不受影响)。 */
    static final String TRUNCATED_NOTICE = "\n[hook 输出超过 " + MAX_OUTPUT_CHARS + " 字符已截断]";

    private final SettingsManager.HooksSettings rules;
    private final Path cwd;
    private final ProcessStarter starter;
    /**
     * 会话级幂等闩(批次 7 §2.13):一个 {@link Hooks} 实例就是一个用户会话,
     * {@link #sessionStart} 只允许真正触发一次。
     *
     * <p><b>为什么放在实例上,而不是靠装配路径跳过</b>:{@code /model} 切换会重建主 loop、
     * 全屏 TUI 每次用户输入都会新建 loop、子代理复用同一实例 —— 这些路径难以逐一保证
     * "绝不再次调用 sessionStart"。用实例级 CAS 把「恰好一次」钉在 Hooks 自身,
     * 任一装配点重复调用都只是无副作用的空操作,并发下也只有一个线程能赢得触发权。
     */
    private final java.util.concurrent.atomic.AtomicBoolean sessionStartFired =
            new java.util.concurrent.atomic.AtomicBoolean();

    /**
     * 观测接缝(批次 6 §2.7):{@link #sessionStart} <b>真正触发</b>的次数
     * (批次 7 §2.13 起:被幂等闩拦下的重复调用不计数,故一个会话恒为 1)。
     *
     * <p><b>为什么数同步触发而不是数异步 starter</b>:真正的 hook 执行是 fire-and-forget
     * 线程,去数它的命令就得赌时序;而"某个 AgentLoop 是否又触发了一次会话启动"
     * 是构造期的同步事实,数真正触发的入口即可确定性断言「一次会话恰好一次」。
     */
    private final java.util.concurrent.atomic.AtomicInteger sessionStartCalls =
            new java.util.concurrent.atomic.AtomicInteger();

    /**
     * 测试接缝:规则与进程启动可注入(超时属于生产实现细节,由 load 的 lambda 携带)。
     *
     * <p><b>为什么 public</b>(批次 7 §2.13):会话级 Hooks 的回归测试放在 {@code cli} 包
     * (要驱动 {@code Cli.runRepl} 等装配点),需要自己构造一个"空规则 + 同步 starter"的
     * 计数实例,而不依赖真实 {@code ~/.jcc/settings.json}。放宽可见性不改任何生产路径。
     */
    public Hooks(SettingsManager.HooksSettings rules, Path cwd, ProcessStarter starter) {
        this.rules = rules;
        this.cwd = cwd;
        this.starter = starter;
    }

    /**
     * 测试接缝(批次 6 §2.7):可替换的 load 工厂,生产恒为 {@link #loadInternal}。
     *
     * <p><b>为什么需要</b>:{@link #load} 是静态入口,测试进程内无法拦截"子代理是否又
     * 读了一遍两层 settings.json"。注入"始终返回同一个计数实例"的工厂后,就能用
     * <b>同步计数</b>确定性地断言「派发 N 个子代理后 load 不再增加」,不必 sleep 赌时序。
     *
     * <p><b>纪律</b>:与 {@code Cli.providerFactoryForTest} 同款——surefire 共用一个
     * fork JVM,漏一份假工厂会污染后续全部用例,故测试必须在 {@code @AfterEach} 传 null 复原。
     */
    private static volatile java.util.function.Function<Path, Hooks> loader = Hooks::loadInternal;

    /**
     * 注入 load 工厂;传 {@code null} 恢复生产实现(测试 {@code @AfterEach} 用)。
     *
     * <p><b>为什么 public</b>(批次 7 §2.13):会话级共享实例的回归测试在 {@code cli} 包,
     * 需要跨包注入"始终返回同一个计数实例"的工厂。与 {@link #sessionStartCalls()} 同款
     * 纯观测接缝,生产路径恒为 {@link #loadInternal}。
     */
    public static void setLoaderForTest(java.util.function.Function<Path, Hooks> f) {
        loader = f == null ? Hooks::loadInternal : f;
    }

    /**
     * 从 settings.json 加载(全局+项目两层),进程接缝取生产实现。
     *
     * @param cwd 项目工作目录(hook 的 cwd 与 stdin.cwd 都取它)
     */
    public static Hooks load(Path cwd) {
        return loader.apply(cwd);
    }

    private static Hooks loadInternal(Path cwd) {
        long timeout = readTimeout(System.getenv());
        return new Hooks(SettingsManager.loadHooks(cwd), cwd,
                (command, stdin) -> runShell(command, stdin, cwd, timeout));
    }

    /** 读超时配置;非法/<=0 回退默认(无超时的 hook 会永久挂死 agent,不给这个选项)。 */
    static long readTimeout(Map<String, String> env) {
        String raw = env.get("JCC_HOOK_TIMEOUT_MS");
        if (raw == null || raw.isBlank()) {
            return DEFAULT_TIMEOUT_MS;
        }
        try {
            long v = Long.parseLong(raw.strip());
            return v > 0 ? v : DEFAULT_TIMEOUT_MS;
        } catch (NumberFormatException e) {
            return DEFAULT_TIMEOUT_MS;
        }
    }

    /**
     * R471:SessionStart 事件(agent 会话启动时,fire-and-forget)——stdout/stderr 不进对话,
     * 退出码只用于告警;异步执行不阻塞启动。
     *
     * <p><b>实例级幂等(批次 7 §2.13)</b>:同一 {@link Hooks} 实例(一个用户会话)只真正
     * 触发一次;重复调用空操作。详见 {@link #sessionStartFired}。
     *
     * @param source 触发来源描述(如 "repl"/"tui"/"headless")
     */
    public void sessionStart(String source) {
        // 会话级幂等(批次 7 §2.13):同一实例只触发一次。/model 重建主 loop、TUI 每次输入
        // 新建 loop、子代理复用同一实例都会再次走到这里 —— 一律由 CAS 拦成空操作,
        // 不依赖每条装配链都记得跳过。赢得触发权的那一次才计入 sessionStartCalls。
        if (!sessionStartFired.compareAndSet(false, true)) {
            return;
        }
        sessionStartCalls.incrementAndGet();
        List<SettingsManager.HookRule> hookRules = this.rules.sessionStart();
        if (hookRules.isEmpty()) {
            return;
        }
        String payload = eventJson("SessionStart", "",
                MAPPER.createObjectNode().put("source", source));
        Thread worker = new Thread(() -> hookRules.forEach(rule -> {
            Result r = starter.start(rule.command(), payload);
            if (r.exitCode() != 0) {
                warn(rule, r, "SessionStart 钩子非零退出(不影响会话)");
            }
        }), "sessionstart-hooks");
        worker.setDaemon(true);
        worker.start();
    }

    /**
     * 观测入口(批次 6 §2.7):供"子代理复用外层 Hooks"测试断言恰好一次。
     *
     * <p><b>为什么 public</b>(批次 7 §2.13):会话级回归测试在 {@code cli} 包,需跨包读取。
     * 语义见 {@link #sessionStartCalls} 字段。
     */
    public int sessionStartCalls() {
        return sessionStartCalls.get();
    }

    /**
     * R471:PreCompact 事件(自动/手动压缩前,fire-and-forget)——同步执行
     * (压缩本身是慢操作,屏障语义可接受)。
     *
     * @param reason 压缩原因(如 "auto:context-limit"/"manual")
     */
    public void preCompact(String reason) {
        for (SettingsManager.HookRule rule : this.rules.preCompact()) {
            Result r = starter.start(rule.command(),
                    eventJson("PreCompact", "", MAPPER.createObjectNode().put("reason", reason)));
            if (r.exitCode() != 0) {
                warn(rule, r, "PreCompact 钩子非零退出(不阻断压缩)");
            }
        }
    }

    /**
     * 组事件 stdin JSON —— <b>六个事件共用这一份形态</b>（R548/P1）。
     *
     * <p><b>此前是两套互不兼容的 schema</b>：{@code PreToolUse}/{@code PostToolUse}/
     * {@code Stop}/{@code UserPromptSubmit} 走 {@code eventJson}（事件名在 {@code event}、
     * 负载嵌在 {@code input} 里），而 {@code SessionStart}/{@code PreCompact} 走另一个
     * 私有方法（事件名在 {@code hook_event_name}、字段平铺在顶层）。同一条 hook 脚本
     * 因此必须同时兼容两种取法：{@code jq -r .event} 在前四个有效、后两个得到 null，
     * 反之亦然。类注释一开始就写着"共用形态"，实现却分了两份 —— 注释不是机制。
     *
     * <p>现收敛为一套，并对齐 Claude Code 的字段名（{@code hook_event_name}），
     * 让从 Claude Code 抄来的现成 hook 脚本能直接用。
     *
     * @param event   事件名（如 {@code PreToolUse}）
     * @param tool    工具名；无工具语义的事件（Stop/UserPromptSubmit/PreCompact/SessionStart）传空串
     * @param payload 事件负载；{@code null} 时写 JSON null
     * @return 一行 JSON（不含换行）
     */
    private String eventJson(String event, String tool, JsonNode payload) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("hook_event_name", event);
        node.put("tool", tool);
        node.set("input", payload == null ? MAPPER.nullNode() : payload);
        node.put("cwd", cwd == null ? "" : cwd.toString());
        node.put("timestamp", Instant.now().toString());
        return node.toString();
    }

    /**
     * PreToolUse:匹配的工具执行前触发;任一匹配的 hook 以 exit 2 退出即阻断。
     *
     * <p>阻断理由取该 hook 的 stderr(调用方转成 is_error tool_result 回给模型,
     * 模型才知道"为什么这次不让做"以及怎么改)。
     *
     * @param tool  工具名
     * @param input 工具入参(原样进 stdin JSON)
     * @return 阻断裁决;null = 放行
     */
    public Block preToolUse(String tool, JsonNode input) {
        for (SettingsManager.HookRule rule : rules.preToolUse()) {
            if (!matches(rule, tool)) {
                continue;
            }
            Result r = starter.start(rule.command(), eventJson("PreToolUse", tool, input));
            if (r.exitCode() == 2) {
                return new Block(firstLine(r.stderr()));
            }
            if (r.exitCode() != 0) {
                warn(rule, r, "不阻断");
            }
        }
        return null;
    }

    /**
     * PostToolUse:工具执行后触发(无论成败);结果只影响 stderr 告警,不反悔工具结果。
     *
     * @param tool    工具名
     * @param id      tool_use id(供脚本关联)
     * @param success 工具是否成功
     * @param preview 结果预览(截断后注入 stdin,供 lint 类脚本判断改了什么)
     */
    public void postToolUse(String tool, String id, boolean success, String preview) {
        for (SettingsManager.HookRule rule : rules.postToolUse()) {
            if (!matches(rule, tool)) {
                continue;
            }
            Result r = starter.start(rule.command(),
                    eventJson("PostToolUse", tool, MAPPER.createObjectNode()
                            .put("toolUseId", id)
                            .put("success", success)
                            .put("preview", preview)));
            if (r.exitCode() != 0) {
                warn(rule, r, "已忽略");
            }
        }
    }

    /**
     * Stop:一轮对话收口时触发(预算熔断/轮次用尽/正常结束都会触发;
     * 异常路径不触发——异常已经是需要人看的信号,不再叠加 hook 噪音)。
     *
     * @param stopReason 本轮停因(end_turn / max_turns / budget_exceeded / …)
     */
    public void stop(String stopReason) {
        for (SettingsManager.HookRule rule : rules.stop()) {
            // R541(P2-11)：Stop 事件没有工具名可匹配。旧实现传 "" 进 matches，而 matcher
            // 是全串 Pattern.matches —— 任何非空 matcher 对 "" 恒 false，于是带 matcher 的
            // Stop 钩子静默不执行（与本方法下方原注释“恒按全部处理”相反）。现不参与匹配。
            Result r = starter.start(rule.command(),
                    eventJson("Stop", "", MAPPER.createObjectNode().put("stopReason", stopReason)));
            if (r.exitCode() != 0) {
                warn(rule, r, "已忽略");
            }
        }
    }

    /** UserPromptSubmit 的裁决:拒绝本次输入 / 补充上下文 / 放行。 */
    public record PromptVerdict(String blockReason, String extraContext) {

        /** 是否拒绝本次输入。 */
        public boolean blocked() {
            return blockReason != null;
        }
    }

    /**
     * UserPromptSubmit(notes/382,阶段十一 G70):用户输入进入模型之前触发,本仓第 4 个事件。
     *
     * <p><b>语义(对齐 Claude Code)</b>:
     * <ul>
     *   <li>exit 2 → <b>拒绝</b>本次输入,stderr 首行作为理由给用户看(不发给模型);</li>
     *   <li>exit 0 且 stdout 非空 → stdout 作为<b>附加上下文</b>拼在用户输入之后;</li>
     *   <li>其它非零退出 → 告警后放行(与 PreToolUse 同口径)。</li>
     * </ul>
     *
     * <p><b>为什么 stdout 是"追加"而不是"替换"</b>:替换语义下,一个只打印一行提示的脚本
     * 会把用户的原话整段吞掉;追加是安全的方向(最坏是多一段噪声)。
     * 需要"改写输入"的场景请用 exit 2 拒绝并说明理由,让用户自己改——
     * 这也是 Claude Code 的选择,偏离原计划里的"stdout 替换"表述,已在 notes/382 记录。
     *
     * @param prompt 用户输入(已完成自定义命令展开与 @文件展开)
     * @return 裁决;永不为 null(无 hook 时即"放行且无补充")
     */
    public PromptVerdict onUserPromptSubmit(String prompt) {
        StringBuilder extra = new StringBuilder();
        for (SettingsManager.HookRule rule : rules.userPromptSubmit()) {
            Result r = starter.start(rule.command(),
                    eventJson("UserPromptSubmit", "", MAPPER.createObjectNode().put("prompt", prompt)));
            if (r.exitCode() == 2) {
                return new PromptVerdict(firstLine(r.stderr()), null);
            }
            if (r.exitCode() != 0) {
                warn(rule, r, "不阻断");
                continue;
            }
            String out = (r.stdout() == null ? "" : r.stdout()).strip();
            if (!out.isEmpty()) {
                if (extra.length() > 0) {
                    extra.append('\n');
                }
                extra.append(out);
            }
        }
        return new PromptVerdict(null, extra.length() == 0 ? null : extra.toString());
    }

    /**
     * matcher 空白 = 匹配全部;否则按正则全串匹配工具名(Stop 事件不参与匹配,恒全部执行)。
     *
     * <p><b>R548(P3)：编译结果要缓存，非法规则只告警一次</b>。此前每次匹配都
     * {@code Pattern.compile} —— hook 是"每次工具调用 × 每条规则"的频次，而正则编译
     * 并非零成本；更糟的是**非法正则每次调用都往 stderr 刷一遍**警告。现在按 matcher
     * 字符串把「编译 + 告警 + 负缓存」收进一次 {@code computeIfAbsent} 原子操作
     * （批次 7 附录 A 发现 1：共享实例后并发度提高，原先三步非原子会重复告警）。
     */
    private boolean matches(SettingsManager.HookRule rule, String tool) {
        if (rule.matcher() == null || rule.matcher().isBlank()) {
            return true; // 空白 matcher = 匹配全部
        }
        // ConcurrentHashMap 保证同一 key 的 mapping function 至多执行一次,故告警恰好一次。
        return MATCHER_CACHE.computeIfAbsent(rule.matcher(), this::compileMatcher)
                .map(pattern -> pattern.matcher(tool).matches())
                .orElse(false); // 非法正则按不匹配处理,绝不误阻断
    }

    /**
     * matcher 正则缓存：成功存 {@code Optional.of(Pattern)}，非法存 {@code Optional.empty()}
     * 作负缓存（{@code ConcurrentHashMap} 不接受 null 值）。
     * 正负结果共用一个容器，避免「缓存」与「已告警」两张表各改各的。
     */
    private final Map<String, Optional<Pattern>> MATCHER_CACHE =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * 编译 matcher；非法正则返回 {@code Optional.empty()} 并告警一次。
     *
     * <p>只由 {@link #MATCHER_CACHE}{@code .computeIfAbsent} 调用，同一 matcher 至多执行一次，
     * 因此这里可以放心地打印告警而不必再做去重。
     *
     * @param matcher 规则里的正则串
     * @return 编译结果；非法时为空
     */
    private Optional<Pattern> compileMatcher(String matcher) {
        try {
            return Optional.of(Pattern.compile(matcher));
        } catch (RuntimeException e) {
            System.err.println("[警告] hook matcher 不是合法正则,已按不匹配处理: "
                    + matcher + " (" + e.getMessage() + ")");
            return Optional.empty();
        }
    }

    /** 非零退出的统一告警(阻断是正常语义,不打日志);短输出直接进日志便于排障。 */
    private static void warn(SettingsManager.HookRule rule, Result r, String consequence) {
        String detail = (r.stderr() == null ? "" : r.stderr()).strip();
        if (detail.isEmpty()) {
            detail = (r.stdout() == null ? "" : r.stdout()).strip();
        }
        System.err.println("[警告] hook 退出码 " + r.exitCode() + "(" + consequence + "): "
                + rule.command() + (detail.isEmpty() ? "" : " — " + firstLine(detail)));
    }

    private static String firstLine(String text) {
        if (text == null || text.isBlank()) {
            return "(无输出)";
        }
        String line = text.strip().split("\n", 2)[0].strip();
        return line.length() > 300 ? dev.jclaudecode.tool.TruncateService.safeCut(line, 300) + "…" : line;
    }

    /**
     * 生产进程实现:平台 shell + stdin 注 JSON + 超时强杀。
     *
     * <p>stdout/stderr 必须并发排空再 waitFor:缓冲区写满会卡死子进程,
     * 这是 ProcessBuilder 的经典死锁(与 BashTool 的双流排空同一坑)。
     * 用虚拟线程排空——廉价且随主线程生命周期。
     *
     * <p><b>取消与超时共用一条清理路径</b>(审查第 2 批 C 路):{@code waitFor}/
     * {@code join} 抛 {@link InterruptedException} 时,进程、三条虚拟线程、管道都还活着。
     * 旧 {@code catch (InterruptedException)} 只 {@code interrupt()}+返回,实测残留
     * 子进程与 3 条虚拟线程;现在两条失败出口都委托 {@link #abortAndCleanup},
     * 不再有"同一个事实两张表,只改了一张"的窗口(批次 1 §8.2 的教训)。
     */
    private static Result runShell(String command, String stdinJson, Path cwd, long timeoutMs) {
        // 取消路径(catch)也要访问这些资源做清理,故声明提到 try 之外、允许为 null
        // (start() 失败时)。proc 是 final 局部量:虚拟线程 lambda 只能捕获
        // effectively-final 变量,而 p 还要被 catch 复用,故分两个名字。
        Process p = null;
        Thread stdinWriter = null;
        Thread outDrain = null;
        Thread errDrain = null;
        // 第 14 批(OPEN-ITEMS §2.23):旧 StringBuffer 无上限累积 + 4KB 块各自
        // new String(...) 独立解码(多字节跨块乱码)。改走 ProcessOutputDrain.Head:
        // InputStreamReader 增量解码 + 头部封顶 MAX_OUTPUT_CHARS。
        ProcessOutputDrain.Head out = new ProcessOutputDrain.Head(MAX_OUTPUT_CHARS);
        ProcessOutputDrain.Head err = new ProcessOutputDrain.Head(MAX_OUTPUT_CHARS);
        try {
            final Process proc = ShellRunner.newProcess(command, cwd).start();
            p = proc;
            // R517(整体审查):stdin 写入挪到虚拟线程。主线程直接 write 时,若 stdinJson
            // 大于管道缓冲(~4-64KB)且钩子脚本不消费 stdin(如 `echo ok`),write() 永久
            // 阻塞 —— waitFor(JCC_HOOK_TIMEOUT_MS) 根本执行不到,超时形同虚设,
            // 一次大 payload 的 Write/Edit 钩子就把整个回合卡死。
            //
            // 审查批次 5 复核:原稿拿到 Thread 引用却从不 join,与 outDrain/errDrain 的
            // 有界 join 口径不一致。此处补齐 —— 不是为了 Result 的数据(它只含 stdout/
            // stderr,stdin 永不回读),而是为了两点:
            //   ① 进程已退出但写线程仍卡在管道 write 上时,Process 的 pipe I/O 会 pin
            //      住载体线程(Java 21 虚拟线程在 ProcessPipe 上仍走 synchronized I/O),
            //      钩子密集时可能饿死调度器;
            //   ② 提前返回会让线程在方法外继续触碰已退出的进程对象。
            // 有界 join 而非无限 join:脚本不读 stdin 时 write 可能一直阻塞,不能让它
            // 拖住主流程 —— 失败出口由 abortAndCleanup 显式 close 写端把它唤醒。
            stdinWriter = Thread.ofVirtual().start(() -> {
                try (var sink = proc.getOutputStream()) {
                    sink.write(stdinJson.getBytes(StandardCharsets.UTF_8));
                } catch (IOException ignored) {
                    // 写失败(管道已断/进程已退):钩子拿不到 stdin,超时与退出码仍可判定
                }
            });
            // R512(审查 §4.4):虚拟线程写、主线程有界 join 后读 → 必须线程安全容器
            outDrain = Thread.ofVirtual().start(() ->
                    out.drain(proc.getInputStream(), ShellRunner.outputCharset()));
            errDrain = Thread.ofVirtual().start(() ->
                    err.drain(proc.getErrorStream(), ShellRunner.outputCharset()));
            boolean finished = proc.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
            if (!finished) {
                // 超时:与取消共用同一清理出口,不在这里各写一份
                return abortAndCleanup(p, stdinWriter, outDrain, errDrain,
                        out, timeoutMs, false);
            }
            outDrain.join(1000);
            errDrain.join(1000);
            stdinWriter.join(1000);
            return new Result(proc.exitValue(), capturedText(out), capturedText(err));
        } catch (InterruptedException e) {
            // 取消:进程/三条虚拟线程/管道都还活着,与超时分支共用 abortAndCleanup(...)。
            // 不再只 interrupt()+返回 —— 那是本轮实测到的零清理缺陷(原 :411-413)。
            return abortAndCleanup(p, stdinWriter, outDrain, errDrain,
                    out, timeoutMs, true);
        } catch (IOException e) {
            return startupFailed(e);
        }
    }

    /**
     * 取消 / 超时两条失败出口的<b>唯一</b>清理路径:杀进程树、断 stdin 写端、有界
     * join 收口三条虚拟线程、恢复中断标记,并按 {@code cancelled} 返回对应 Result。
     *
     * <p><b>为什么只能有一个方法</b>:批次 1 §8.2 修 {@code StdioTransport} 时,
     * 超时分支补了 {@code markBrokenAndClose()}、中断分支没补 —— 同一个事实两张表,
     * 只改了一张。这里取消/超时都委托本方法,以后要加清理项只改一处。
     *
     * <p><b>中断语义</b>(参考 {@code StdioTransport.markBrokenAndClose()}):取消由
     * {@code waitFor} 抛 {@link InterruptedException} 进入,JDK 此时已清中断标志;
     * 若进方法就置位,下面的 {@code join(1000)} 会立刻抛 {@code InterruptedException},
     * 三条虚拟线程来不及收口、树杀也可能不完整。故先 {@link Thread#interrupted()}
     * 临时消费中断位,让清理完整跑完,{@code finally} 里按"是否取消 / 清理期间是否
     * 被再次中断"原样恢复 —— 上层仍需感知这次取消。
     *
     * <p><b>复用批次 1 挂账 6.5 已落地的手法</b>:{@code destroyForcibly()} 只保证
     * 直接子进程被杀;若 hook 派生出仍存活的孙进程,管道读端仍被持有,
     * {@code stdinWriter} 会一直卡在 {@code write} 上、有界 join 超时后泄漏并持有
     * 已销毁的 Process。显式 {@code getOutputStream().close()} 断开写端,让卡住的
     * {@code write} 立刻抛 {@code IOException} 而收尾(不新增平行实现)。
     * 先 {@code descendants()} 快照收掉孙进程、再 {@code destroyForcibly()} 收直接
     * 子进程;进程读端随之关闭,主线程随后的 close 才不会被阻塞中的写端拖住。
     *
     * @param p           本次 hook 的进程,启动失败时为 {@code null}
     * @param stdinWriter stdin 写入虚拟线程,可能为 {@code null}
     * @param outDrain    stdout 排空虚拟线程,可能为 {@code null}
     * @param errDrain    stderr 排空虚拟线程,可能为 {@code null}
     * @param out         已排空的 stdout(超时文案原样带回;超限时附截断提示)
     * @param timeoutMs   超时阈值(超时文案原样带回)
     * @param cancelled   true = 取消(被中断),false = 超时
     * @return exitCode -1 的 Result,stderr 区分取消与超时
     */
    private static Result abortAndCleanup(Process p, Thread stdinWriter, Thread outDrain,
                                         Thread errDrain, ProcessOutputDrain.Head out,
                                         long timeoutMs, boolean cancelled) {
        boolean interrupted = Thread.interrupted();
        try {
            if (p != null) {
                p.descendants().forEach(ProcessHandle::destroyForcibly);
                p.destroyForcibly();
                try {
                    p.getOutputStream().close();
                } catch (IOException ignored) {
                    // 与 stdinWriter 的 try-with-resources 关闭可能并发,重复关闭无害
                }
            }
            if (outDrain != null) outDrain.join(1000);
            if (errDrain != null) errDrain.join(1000);
            if (stdinWriter != null) stdinWriter.join(1000);
        } catch (InterruptedException e) {
            interrupted = true;   // 清理期间被再次中断:标记带回,交给 finally 恢复
        } finally {
            if (cancelled || interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        if (cancelled) {
            return new Result(-1, "", "hook 等待被中断");
        }
        return new Result(-1, capturedText(out), "hook 超时(" + timeoutMs
                + "ms,可用 JCC_HOOK_TIMEOUT_MS 调整),已强杀");
    }

    /** 捕获快照 + 超限截断提示(仅超限时追加;首行/首段语义不受影响)。 */
    private static String capturedText(ProcessOutputDrain.Head capture) {
        return capture.text() + (capture.truncated() ? TRUNCATED_NOTICE : "");
    }

    /**
     * 启动失败与"进程已起来、需要收口"是两类失败,不经过 {@link #abortAndCleanup}
     * (此时没有进程、也没有虚拟线程要收),单独返回启动失败文案。
     */
    private static Result startupFailed(IOException e) {
        return new Result(-1, "", "hook 启动失败: " + e.getMessage());
    }

    }
