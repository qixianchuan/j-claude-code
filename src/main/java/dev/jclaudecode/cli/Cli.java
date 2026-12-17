package dev.jclaudecode.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.jclaudecode.llm.ChatProvider;
import dev.jclaudecode.llm.Providers;
import dev.jclaudecode.loop.AgentLoop;
import dev.jclaudecode.loop.Approver;
import dev.jclaudecode.loop.SystemPrompts;
import dev.jclaudecode.loop.ToolObserver;
import dev.jclaudecode.mcp.McpClient;
import dev.jclaudecode.mcp.McpConfig;
import dev.jclaudecode.mcp.McpPromptTool;
import dev.jclaudecode.mcp.McpResourceTool;
import dev.jclaudecode.mcp.McpTool;
import dev.jclaudecode.mcp.StdioTransport;
import dev.jclaudecode.mcp.Transports;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.tool.BashTool;
import dev.jclaudecode.tool.EditTool;
import dev.jclaudecode.tool.GlobTool;
import dev.jclaudecode.tool.GrepTool;
import dev.jclaudecode.tool.MemoryTool;
import dev.jclaudecode.tool.PermissionGate;
import dev.jclaudecode.tool.ReadTool;
import dev.jclaudecode.tool.RepoMapTool;
import dev.jclaudecode.tool.TaskTool;
import dev.jclaudecode.tool.ToolRegistry;
import dev.jclaudecode.tool.ToolSearchTool;
import dev.jclaudecode.tool.ToolSpec;
import dev.jclaudecode.tool.WebFetchTool;
import dev.jclaudecode.tool.WebSearchTool;
import dev.jclaudecode.tool.WriteTool;
import dev.jclaudecode.tui.Tui;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * 命令行入口与 REPL 主循环(FR-30):负责参数解析、provider/工具/会话的组装,
 * 然后按模式分派到三条执行路径——headless(非交互,{@code -p})、
 * resume(恢复已有会话,{@code --resume})、interactive(交互 REPL,默认)。
 *
 * <p><b>两种运行形态</b>:
 * <ul>
 *   <li><b>非交互(headless)</b>:{@code -p "<任务>"}。跑一轮就退出,
 *       输出单行 JSON 供 CI 消费;写操作默认拒绝(没有人在场确认),
 *       因此权限策略是 {@code Approver.alwaysDeny()}。</li>
 *   <li><b>交互(REPL)</b>:默认。真机 tty 且未禁用时会优先进入全屏 TUI
 *       ({@code dev.jclaudecode.tui.Fullscreen}),初始化失败再回退到区块模式;
 *       循环内支持 {@code /exit} {@code /compact} {@code /model} {@code /plan} 斜杠命令。</li>
 * </ul>
 *
 * <p><b>设计取舍</b>:本类是 {@code static} 方法集合(构造私有),不持有实例状态,
 * 因为一次进程只有一次 CLI 生命周期,做成单例反而要处理线程安全。
 * 所有可失败路径都返回退出码而不是抛异常,便于 {@link dev.jclaudecode.Main} 直接
 * {@code System.exit};这也让测试可以断言退出码而不会被 exit 杀掉 JVM。
 *
 * <p><b>已知约束</b>:交互模式的用户输入与权限确认必须共享同一个 {@code BufferedReader}。
 * 若各建一个缓冲层去包 {@code System.in},先创建的那个会预读并吃掉后者的字节,
 * 表现是"莫名其妙丢一行输入"。因此 {@code approverFor(bypass, reader)} 接收主循环
 * 那个 reader,headless 场景传 {@code null} 表示"无人可问"。
 *
 * <p><b>协作方</b>:{@code dev.jclaudecode.llm.Providers}(provider 构建)、
 * {@code dev.jclaudecode.tool.ToolRegistry} 与各内置工具、
 * {@code dev.jclaudecode.session.Session}、
 * {@code dev.jclaudecode.loop.AgentLoop}、
 * {@code dev.jclaudecode.mcp.McpClient}(MCP 工具扩展)、
 * {@code dev.jclaudecode.tui.Tui} / {@code Fullscreen}。
 */
public final class Cli {

    private Cli() {
    }

    /**
     * 解析结果(notes/33 D3):纯数据承载全部旗标,由 {@link #parseArgs} 纯函数产出。
     * {@code help} 与 {@code error} 是"分派信号":help=true → 打印帮助返回 0;
     * error 非空 → 打印错误返回 2。两者都非真时按模式分派。
     */
    record CliConfig(String printPrompt, boolean bypass, boolean planAtStartup, boolean serve,
                     String resumeSession, String modelOverride, String systemPromptFile,
                     boolean continueLast, String outputFormat, String jsonSchema,
                     boolean help, boolean version, String error) {

        static CliConfig ok(String printPrompt, boolean bypass, boolean planAtStartup, boolean serve,
                            String resumeSession, String modelOverride, String systemPromptFile,
                            boolean continueLast, String outputFormat, String jsonSchema) {
            return new CliConfig(printPrompt, bypass, planAtStartup, serve, resumeSession,
                    modelOverride, systemPromptFile, continueLast, outputFormat, jsonSchema,
                    false, false, null);
        }

        static CliConfig requestHelp() {
            return new CliConfig(null, false, false, false, null, null, null, false, null, null,
                    true, false, null);
        }

        static CliConfig requestVersion() {
            return new CliConfig(null, false, false, false, null, null, null, false, null, null,
                    false, true, null);
        }

        static CliConfig fail(String message) {
            return new CliConfig(null, false, false, false, null, null, null, false, null, null,
                    false, false, message);
        }
    }

    /** headless 输出格式(notes/333,学自 soloncode-ref run-headless-mode.md 的三格式约定)。 */
    static final String FORMAT_TEXT = "text";
    static final String FORMAT_JSON = "json";
    static final String FORMAT_STREAM_JSON = "stream-json";

    /** 版本号单一来源:与 pom.xml <version> 同步(0.5.0,notes/358 版本推进轮)。 */
    static final String VERSION = "0.8.0";

    /** `--serve` 优雅停机的宽限期：SIGINT/SIGTERM 时等待在途 /run 完成并落盘的上限。 */
    static final long SERVE_SHUTDOWN_GRACE_MS = 10_000L;

    /**
     * 纯函数参数解析(notes/33 D3):无 IO、无 System.err,全部结果放进 {@link CliConfig}。
     * 便于单测全分支;IO 留在 {@link #run} 消费。
     *
     * @param args 命令行参数;为 null 时返回 {@link CliConfig#fail}
     * @return 解析结果;error 非空表示参数错误,help 表示请求帮助
     */
    static CliConfig parseArgs(String[] args) {
        if (args == null) {
            return CliConfig.fail("参数为 null");
        }
        String printPrompt = null;
        boolean bypass = false;
        boolean planAtStartup = false;
        boolean serve = false;
        String resumeSession = null;
        String modelOverride = null;
        String systemPromptFile = null;
        boolean continueLast = false;
        String outputFormat = null;
        String jsonSchema = null;
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "-p", "--print" -> printPrompt = "";
                case "--dangerously-skip-permissions" -> bypass = true;
                case "-h", "--help" -> { return CliConfig.requestHelp(); }
                case "-V", "--version" -> { return CliConfig.requestVersion(); }
                case "--resume" -> resumeSession = "";
                case "--continue" -> continueLast = true;
                case "--serve" -> serve = true;
                case "--plan" -> planAtStartup = true;
                case "--output-format" -> {
                    if (i + 1 >= args.length) {
                        return CliConfig.fail("--output-format 需要一个格式名:"
                                + " text | json | stream-json");
                    }
                    outputFormat = args[++i];
                    if (!FORMAT_TEXT.equals(outputFormat) && !FORMAT_JSON.equals(outputFormat)
                            && !FORMAT_STREAM_JSON.equals(outputFormat)) {
                        return CliConfig.fail("未知输出格式: " + outputFormat
                                + "(可选: text | json | stream-json)");
                    }
                }
                case "--system-prompt" -> {
                    if (i + 1 >= args.length) {
                        return CliConfig.fail("--system-prompt 需要一个文件路径(内容将覆盖内置默认系统提示词)");
                    }
                    systemPromptFile = args[++i];
                }
                case "--json-schema" -> {
                    if (i + 1 >= args.length) {
                        return CliConfig.fail("--json-schema 需要一个文件路径或内联 JSON Schema");
                    }
                    jsonSchema = args[++i];
                }
                case "--model", "-m" -> {
                    if (i + 1 >= args.length) {
                        return CliConfig.fail("--model 需要一个模型名(如 claude-sonnet-4-6 / gpt-4o-mini)");
                    }
                    modelOverride = args[++i];
                }
                default -> {
                    if (printPrompt != null && printPrompt.isEmpty()) {
                        printPrompt = arg;
                    } else if (resumeSession != null && resumeSession.isEmpty()) {
                        resumeSession = arg;
                    } else {
                        return CliConfig.fail("未知参数: " + arg + "(见 --help)");
                    }
                }
            }
        }
        if (continueLast && printPrompt != null) {
            // 刻意取舍(notes/333):--continue 走"恢复会话进交互"的既有 resume 链路,
            // 而 -p 用的是新建会话的 headless 链路,两者合流要重做 meta 模型解析;
            // 与其静默选一条,不如明确拒绝——后续若有需求再按 --resume 的路径合并
            return CliConfig.fail("--continue 与 -p/--print 暂不能同时使用:"
                    + " 请改用 --resume <id> -p <任务>");
        }
        if (serve && printPrompt != null) {
            // --serve 与 -p 同时出现:--serve 是"起 HTTP 服务常驻等待请求",
            // -p 是"跑一轮 headless 就退出",语义互斥。若放行,run() 里
            // printPrompt != null 分支先于 serve 分支返回,服务根本不会启动,
            // 就会被静默当成单次 headless 跑完退出。改为与 --continue + -p 一致,
            // 显式拒绝不让用户踩这个静默坑。
            return CliConfig.fail("--serve 与 -p/--print 暂不能同时使用:"
                    + " 请改用 --serve 单独使用,或 -p 单独使用(headless 单次)");
        }
        if (outputFormat != null && printPrompt == null) {
            return CliConfig.fail("--output-format 仅用于 -p/--print 的无头模式");
        }
        if (jsonSchema != null && printPrompt == null) {
            return CliConfig.fail("--json-schema 仅用于 -p/--print 的无头模式");
        }
        return CliConfig.ok(printPrompt, bypass, planAtStartup, serve, resumeSession,
                modelOverride, systemPromptFile, continueLast, outputFormat, jsonSchema);
    }

    /**
     * CLI 主入口:解析参数 → 组装依赖 → 分派到 resume / headless / interactive。
     *
     * <p><b>参数表</b>:
     * <table border="1" cellpadding="4" summary="命令行参数">
     *   <caption>支持的命令行参数</caption>
     *   <tr><th>参数</th><th>含义</th></tr>
     *   <tr><td>{@code -p}, {@code --print}</td>
     *       <td>headless 模式:后跟(或紧邻的)任务描述,跑一轮输出 JSON 后退出。
     *           写操作默认拒绝。</td></tr>
     *   <tr><td>{@code --dangerously-skip-permissions}</td>
     *       <td>跳过所有权限确认(危险)。与 {@code --plan} 冲突时以本旗标为准(plan 被禁用)。</td></tr>
     *   <tr><td>{@code -h}, {@code --help}</td>
     *       <td>打印帮助到 stdout 并返回 0。</td></tr>
     *   <tr><td>{@code --resume <id|路径>}</td>
     *       <td>恢复已有会话:可传会话 id 前缀或 {@code .jsonl} 路径;沿用会话 meta 记录的模型。</td></tr>
     *   <tr><td>{@code --plan}</td>
     *       <td>启动即进入 plan 模式(只读探索,不修改文件)。</td></tr>
     *   <tr><td>{@code --system-prompt <文件>}</td>
     *       <td>用文件内容覆盖内置默认系统提示词;文件缺失时告警并退回默认。</td></tr>
     *   <tr><td>{@code --model <名>}, {@code -m <名>}</td>
     *       <td>指定模型;优先级高于会话 meta 里记录的模型。</td></tr>
     * </table>
     * 参数按顺序扫描;缺少选项值立即返回 2,不会落到"未知参数"分支。
     *
     * <p><b>返回值(退出码)含义</b>:
     * <ul>
     *   <li>{@code 0} —— 正常结束,或 {@code -h/--help};</li>
     *   <li>{@code 1} —— 运行期错误:会话创建/落盘失败、provider 初始化之外的异常、
     *       恢复会话失败、交互循环中的 {@link IOException};</li>
     *   <li>{@code 2} —— 命令行参数错误(未知参数、{@code --model}/{@code --system-prompt}
     *       缺值、provider 构建失败如密钥缺失),以及 headless 命中
     *       {@code max_turns} 上限(便于 CI 区分"没跑完"和"跑失败");</li>
     *   <li>{@code 130} —— 被 {@link InterruptedException} 中断(128+SIGINT 惯例)。</li>
     * </ul>
     *
     * <p>本方法<u>不</u>调用 {@code System.exit},退出码由调用方决定如何使用,
     * 这样单测可以直接断言返回值。
     *
     * @param args 命令行参数;为 {@code null} 时按参数错误处理(返回 2)
     * @return 进程退出码,见上表
     */
    public static int run(String[] args) {
        CliConfig cfg = parseArgs(args);
        if (cfg.error() != null) {
            System.err.println(cfg.error());
            return 2;
        }
        if (cfg.help()) {
            help(System.out);
            return 0;
        }
        if (cfg.version()) {
            System.out.println("jcc " + VERSION);
            return 0;
        }
        String printPrompt = cfg.printPrompt();
        boolean bypass = cfg.bypass();
        boolean planAtStartup = cfg.planAtStartup();
        boolean serve = cfg.serve();
        String resumeSession = cfg.resumeSession();
        String modelOverride = cfg.modelOverride();
        String systemPromptFile = cfg.systemPromptFile();
        String outputFormat = cfg.outputFormat();
        Path cwd = Path.of("").toAbsolutePath().normalize();
        // 批次 7 §2.13:会话级 Hooks 在顶层装配**一次**,向下贯穿 registerTaskTool / newLoop /
        // interactive / resume 全部装配点与 runRepl 的 onUserPromptSubmit。此前主 loop、
        // SubAgents、promptHooks 各自 Hooks.load(一次会话读 2~4 遍两层 settings.json),
        // /model 重建还会重复 fire SessionStart。现在全部共用这一个实例(配合 Hooks.sessionStart
        // 的实例级幂等,一个会话恰好 load 一次、恰好 fire 一次)。
        dev.jclaudecode.tool.Hooks sessionHooks = dev.jclaudecode.tool.Hooks.load(cwd);

        // --continue(notes/333,学自 soloncode-ref ContinueCommand):等价于"自动解析最近会话 id
        // 的 --resume",省掉手工复制会话 id;无会话时明确报错而不是静默新开一个
        if (resumeSession == null && cfg.continueLast()) {
            try {
                List<Path> sessions = Session.listSessions(cwd);
                if (sessions.isEmpty()) {
                    System.err.println("没有可继续的会话:当前项目目录下未找到任何 .jsonl 会话文件");
                    return 1;
                }
                String name = sessions.get(0).getFileName().toString();
                resumeSession = name.endsWith(".jsonl") ? name.substring(0, name.length() - 6) : name;
            } catch (IOException e) {
                System.err.println("查找最近会话失败: " + e.getMessage());
                return 1;
            }
        }
        ToolRegistry tools = defaultTools();
        // Todo 工具(notes/372,阶段十 G58):需要 cwd 定位清单文件,在 registry 建好后补注册
        // (与 task 同款"provider/cwd 就绪后注册"模式);工具总数 defaultTools 11 + task + todo
        // + goal(goal 模式激活时动态注册)= 14(R535 文档轮校正:旧注释停在 9)
        tools.register(new dev.jclaudecode.tool.TodoTool(new dev.jclaudecode.tool.TodoStore(cwd)));
        PermissionGate gate = PermissionGate.defaults();
        gate.setBypassAll(bypass);
        // 分层组装一次,贯穿 resume/headless/interactive(ADR-011;每轮动态段由 AgentLoop 组装时已含启动时 cwd/os/date)
        String systemPrompt = assembledSystemPrompt(cwd, systemPromptFile);

        // 结构化输出约束(notes/339):schema 读不到就当参数错误(2)退出,别等到跑完才发现
        String jsonSchemaText = null;
        if (cfg.jsonSchema() != null) {
            try {
                jsonSchemaText = JsonSchemaGuard.readSchema(cfg.jsonSchema());
            } catch (IOException e) {
                System.err.println(e.getMessage());
                return 2;
            }
            systemPrompt += "\n\n" + JsonSchemaGuard.instruction(jsonSchemaText);
        }

        // 恢复会话:先取 meta 里的默认模型(--model 旗标优先),再建 provider(notes/14 D3)
        if (resumeSession != null) {
            // R507(审查 §2.2):--resume <id> -p <任务> 必须走无头恢复(见 resumeMode 的说明)。
            if (resumeMode(resumeSession, printPrompt) == ResumeMode.HEADLESS) {
                return resumeHeadless(resumeSession, printPrompt, cwd, tools, gate, bypass,
                        modelOverride, systemPrompt, outputFormat, jsonSchemaText, sessionHooks);
            }
            return resumeSession(resumeSession, cwd, tools, gate, bypass, modelOverride,
                    systemPrompt, sessionHooks);
        }

        ChatProvider provider;
        try {
            provider = providerForRun(modelOverride);
        } catch (RuntimeException e) {
            System.err.println(e.getMessage());
            return 2;
        }

        Session session;
        try {
            session = Session.create(cwd);
            session.writeMeta(metaFor(provider, session));
        } catch (IOException e) {
            System.err.println("创建会话失败: " + e.getMessage());
            return 1;
        }
        System.err.println("对话模型: " + provider.info().displayName());
        System.err.println("会话: " + session.sessionId() + " | 转写: " + session.transcriptFile());

        // 子代理工具(notes/323):provider 就绪后注册,headless/interactive 共用;
        // 轮3 子代理固定用启动时模型(/model 跟随留轮4 并行改造时一并处理)
        // 批次 7 §2.13:透传会话级 Hooks,SubAgents 不再自行 load
        registerTaskTool(tools, gate, cwd, provider, sessionHooks);

        if (printPrompt != null) {
            // 无头输出(notes/333):三种格式共用同一个 HeadlessOutput——它同时是 ToolObserver,
            // 这样工具事件与文本增量都能落到同一条输出通道
            HeadlessOutput out = new HeadlessOutput(
                    outputFormat == null ? FORMAT_JSON : outputFormat, System.out,
                    session.sessionId(), provider.info().displayName(), toolNames(tools),
                    dev.jclaudecode.llm.UsageTracker.shared());
            return headless(newLoop(provider, tools, gate, approverFor(bypass, null),
                    session, cwd, out, systemPrompt, sessionHooks), printPrompt, out, jsonSchemaText);
        }
        if (serve) {
            // 无头 HTTP SSE 服务(notes/329,轮9):同 headless 内核,零依赖 JDK httpserver;
            // token 必须来自 JCC_HTTP_TOKEN(未配置则 start 拒绝——不提供无鉴权模式)
            // 批次 7 §2.13:一个 serve 进程只有一个 newLoop / 一个 session / 一个 sessionHooks,
            // 所有 /run 请求都是同一会话里的一次 runOnce(见 HeadlessHttpServer 的 executor
            // 复用同一 serveLoop 且 execLock 串行),故 SessionStart 整进程恰好一次是正确边界。
            AgentLoop serveLoop = newLoop(provider, tools, gate, approverFor(bypass, null),
                    session, cwd, ToolObserver.noop(), systemPrompt, sessionHooks);
            HeadlessHttpServer server = new HeadlessHttpServer(
                    System.getenv("JCC_HTTP_TOKEN"),
                    (prompt, onDelta) -> serveLoop.runOnce(prompt,
                            // AgentLoop 的 delta 回调是 Consumer(不抛受检异常);
                            // SSE 写流失败属传输层故障,包 UncheckedIOException 上抛由执行路径收尾
                            text -> {
                                if (text != null && !text.isEmpty()) {
                                    try {
                                        onDelta.accept(text);
                                    } catch (IOException e) {
                                        throw new java.io.UncheckedIOException(e);
                                    }
                                }
                            }).finalText());
            Thread shutdownHook = new Thread(() -> {
                if (!server.stopGracefully(SERVE_SHUTDOWN_GRACE_MS)) {
                    System.err.println("[警告] HTTP 服务关闭宽限期已到(" + SERVE_SHUTDOWN_GRACE_MS
                            + "ms),仍有在途请求未完成,已强制停止");
                }
            }, "jcc-serve-shutdown");
            try {
                int port = server.start(0);
                Runtime.getRuntime().addShutdownHook(shutdownHook);
                System.err.println("HTTP SSE 服务已启动: http://127.0.0.1:" + port
                        + " (/run POST {\"prompt\":...}, Authorization: Bearer <JCC_HTTP_TOKEN>; /health 探活)");
                Thread.currentThread().join(); // 服务长驻:主线程挂起,进程由 kill/SIGINT 结束
                return 0;
            } catch (IllegalStateException e) {
                System.err.println(e.getMessage());
                return 2;
            } catch (IOException e) {
                System.err.println("HTTP 服务启动失败: " + e.getMessage());
                return 1;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return 130;
            } finally {
                try {
                    Runtime.getRuntime().removeShutdownHook(shutdownHook);
                } catch (IllegalStateException ignored) {
                    // JVM 已在停机流程中：hook 正在/已经执行，无需移除
                }
                server.stop();
            }
        }
        return interactive(provider, tools, gate, session, cwd, bypass, planAtStartup,
                systemPrompt, sessionHooks);
    }

    /** 注册全套默认工具(FR-10~17 + FR-18 ToolSearch;G57 WebFetch,notes/375)。 */
    static ToolRegistry defaultTools() {
        ToolRegistry tools = new ToolRegistry();
        tools.register(new BashTool());
        tools.register(new ReadTool());
        tools.register(new EditTool());
        tools.register(new WriteTool());
        tools.register(new GlobTool());
        tools.register(new GrepTool());
        tools.register(new RepoMapTool());
        tools.register(new MemoryTool());
        tools.register(new WebFetchTool());
        // R467-468(notes/396):WebSearch——免 key 搜索,端点可配;出网同 WebFetch 口径默认询问
        tools.register(new WebSearchTool());
        tools.register(new ToolSearchTool(tools)); // 检索全部注册工具(内置+MCP,FR-18/notes/30)
        return tools;
    }

    /**
     * provider 工厂缝隙(R541,台账 P2-7)。
     *
     * <p><b>为什么需要</b>:{@link dev.jclaudecode.llm.Providers#fromEnv} 只读环境变量
     * ({@code ANTHROPIC_API_KEY} 等),而测试进程内改不了环境变量 —— 于是 {@link #run} 里
     * "provider 就绪之后"的整段非交互装配(建会话 → 写 meta → registerTaskTool →
     * HeadlessOutput 组装 → 退出码映射)一格都驱动不到,台账因此记 {@code Cli.run()}
     * 非交互分支只有 5% 覆盖。缝隙注入假 provider 后,跑的是**真实**的 {@code run()} 全流程。
     *
     * <p><b>不是产品配置项</b>:只能通过包内 {@link #providerFactoryForTest} 改,生产路径
     * 恒为默认实现 {@code Providers::fromEnv};行为与加缝隙前逐字一致。
     *
     * <p><b>用毕必须复原</b>:本仓 surefire 刻意不开并行、共用一个 fork JVM,漏一份假
     * provider 给后续用例会污染整个测试会话 —— 测试须在 {@code @AfterEach} 传 {@code null} 还原。
     *
     * <p>public:批次 7 起 {@link #providerFactoryForTest} 被 {@code tui} 包的测试调用,
     * 参数类型若仍是包私有,跨包连 lambda 都无法推断(实测编译期即报"不是公共的")。
     */
    public interface ProviderFactory {
        ChatProvider create(String modelOverride);
    }

    private static ProviderFactory providerFactory = Providers::fromEnv;

    /**
     * 注入 provider 工厂;传 {@code null} 恢复生产实现(测试 {@code @AfterEach} 用)。
     *
     * <p>public:批次 7 起 TUI 的 {@code /model} 也走 {@link #providerForRun},
     * 两端必须能注入同一个假 provider,否则 TUI 的重建路径在测试里根本驱动不了。
     */
    public static void providerFactoryForTest(ProviderFactory factory) {
        providerFactory = factory == null ? Providers::fromEnv : factory;
    }

    /**
     * 按当前配置构建 provider(生产 = 环境变量;测试 = 注入的工厂)。
     *
     * <p>public:供 {@code tui} 包的 {@code /model} 重建共用,消除"REPL 可注入、
     * TUI 硬编码 {@code Providers.fromEnv}"的双端漂移(批次 7 附录 A 发现 2)。
     * 生产默认仍是 {@code Providers::fromEnv},行为不变。
     */
    public static ChatProvider providerForRun(String modelOverride) {
        return providerFactory.create(modelOverride);
    }

    /** 统一构建 AgentLoop(初始与 /model 重建共用,notes/14 D2);systemPrompt 为分层组装结果。 */
    static AgentLoop newLoop(ChatProvider provider, ToolRegistry tools, PermissionGate gate,
            Approver approver, Session session, Path cwd, ToolObserver observer, String systemPrompt) {
        return new AgentLoop(provider, tools, gate, approver, session, cwd, systemPrompt,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS, observer);
    }

    /**
     * 批次 7 §2.13 会话级重载:复用顶层已加载的 {@code sessionHooks},不 Hooks.load;
     * loop 走 AgentLoop 的 11 参注入构造(复用实例、不 fire)。SessionStart 由
     * {@code Hooks.sessionStart} 的<b>实例级幂等</b>保证整个会话恰好一次——初始 loop 触发,
     * /model 重建的 loop 再次调用即空操作。旧 8 参签名一字未动(自行 load+fire,供单 loop
     * 调用方与既有测试使用)。
     */
    static AgentLoop newLoop(ChatProvider provider, ToolRegistry tools, PermissionGate gate,
            Approver approver, Session session, Path cwd, ToolObserver observer, String systemPrompt,
            dev.jclaudecode.tool.Hooks sessionHooks) {
        sessionHooks.sessionStart("cli");
        return new AgentLoop(provider, tools, gate, approver, session, cwd, systemPrompt,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS, observer, sessionHooks);
    }

    /**
     * 注册子代理工具(notes/323):headless/interactive/resume 共用一套注册时机——
     * 在 provider 就绪后的调用方侧执行。子会话文件落在 {@code .jcc/subagents/}。
     */
    public static void registerTaskTool(ToolRegistry tools, PermissionGate gate, Path cwd, ChatProvider provider) {
        tools.register(new TaskTool(new SubAgents(
                () -> provider, () -> ToolObserver.noop(), gate, cwd, cwd.resolve(".jcc"))));
    }

    /**
     * 批次 7 §2.13 会话级重载:把顶层已加载的 Hooks 透传给 SubAgents(7 参构造),
     * 子代理不再自行 Hooks.load。旧 4 参 public 签名一字未动(自行加载,供单 loop 调用方使用)。
     */
    public static void registerTaskTool(ToolRegistry tools, PermissionGate gate, Path cwd,
            ChatProvider provider, dev.jclaudecode.tool.Hooks sessionHooks) {
        tools.register(new TaskTool(new SubAgents(
                () -> provider, () -> ToolObserver.noop(), gate, cwd, cwd.resolve(".jcc"),
                dev.jclaudecode.llm.Providers::fromEnv, sessionHooks)));
    }

    /**
     * 分层组装系统提示词(ADR-011 / notes/26):override(--system-prompt 文件)覆盖默认,
     * settings system_append 追加,尾部动态上下文{cwd, platform, date}。
     * override 文件缺失 → 警告退回默认;均无 → 纯默认。
     */
    static String assembledSystemPrompt(Path cwd, String overrideFile) {
        String override = null;
        if (overrideFile != null) {
            Path file = null;
            try {
                file = Path.of(overrideFile);
            } catch (java.nio.file.InvalidPathException e) {
                // 第 24 批:非法路径字符(Windows * ? " / NUL 等)曾直接把 InvalidPathException
                // 抛到 run() 外层导致启动崩溃;与"文件缺失/读取失败"同口径告警并退回默认。
                System.err.println("[警告] --system-prompt 路径无效,退回默认系统提示词: "
                        + overrideFile + " (" + e.getReason() + ")");
            }
            if (file != null && (file.isAbsolute() || java.nio.file.Files.exists(file))) {
                try {
                    override = java.nio.file.Files.readString(file, StandardCharsets.UTF_8);
                } catch (IOException e) {
                    System.err.println("[警告] --system-prompt 文件读取失败,退回默认系统提示词: "
                            + overrideFile + " (" + e.getMessage() + ")");
                }
            } else if (file != null) {
                System.err.println("[警告] --system-prompt 文件不存在,退回默认系统提示词: " + overrideFile);
            }
        }
        String append = dev.jclaudecode.tool.SettingsManager.loadSystemAppend(cwd).systemAppend();
        String prompt = SystemPrompts.build(override, append, cwd.toString(),
                System.getProperty("os.name", ""));
        // 项目约定注入(notes/366,阶段十 G55):全局+项目根 JCC.md 启动即加载;
        // 子目录级按需(Read 触达时由 AgentLoop 注入),这里只做启动段
        String conventions = ProjectContext.bootSection(cwd);
        if (conventions != null) {
            prompt += "\n\n" + conventions;
        }
        // 技能清单注入(notes/325,轮5):有已安装技能时附清单段(渐进式披露,正文按需 Read)
        String skillSection = Skills.skillSection(cwd);
        if (skillSection != null) {
            prompt += "\n\n" + skillSection;
        }
        // 自定义子代理角色清单注入(notes/332,轮12):有 agents/*.md 时附角色段,
        // 让模型知道 task 工具的 subagent 参数可填哪些名字(纯自定义角色才会注入)
        String roleSection = AgentRoles.roleSection(cwd);
        if (roleSection != null) {
            prompt += "\n\n" + roleSection;
        }
        // 长期记忆注入(notes/326,轮6):有沉淀记忆时附记忆段(超限截断,全文按需 read)
        String memorySection = dev.jclaudecode.tool.MemoryStore.memorySection(cwd);
        if (memorySection != null) {
            prompt += "\n\n" + memorySection;
        }
        // 动态上下文追加 git 信息(notes/47 D1/D2):分支名 + 是否有未提交修改
        String gitInfo = gitContext(cwd);
        if (!gitInfo.isEmpty()) {
            prompt += gitInfo;
        }
        return prompt;
    }

    /**
     * 当前 provider 是否支持强度参数(notes/386):OpenAI 侧看 {@code reasoning_effort},
     * Anthropic 侧看扩展思考预算。两端共用 {@code /effort},但"是否生效"必须按方言回答。
     */
    public static boolean modelSupportsEffort(String model) {
        return isAnthropicProvider()
                ? dev.jclaudecode.llm.ModelDialect.supportsAnthropicThinking(model)
                : dev.jclaudecode.llm.ModelDialect.supportsReasoningEffort(model);
    }

    /** 当前方言下"强度如何落地"的一句话说明(notes/386)。 */
    static String effortDialectNote(String model) {
        if (isAnthropicProvider()) {
            Integer budget = dev.jclaudecode.llm.ModelDialect.anthropicThinkingBudget(model);
            return budget == null
                    ? "当前模型按命名判断不支持扩展思考(JCC_ANTHROPIC_THINKING=1 可强制)"
                    : "Anthropic thinking 预算 " + budget + " tok";
        }
        return "OpenAI reasoning_effort";
    }

    /**
     * /effort 的执行与展示(notes/376,阶段十 G62):无参显示当前口径,off 清除覆盖,
     * 合法级别设置会话覆盖。纯逻辑抽成静态方法便于直测;支持性判定经函数式参数注入。
     *
     * @param arg             命令参数(""=查看,off=清除,否则为级别)
     * @param supportsChecker 模型是否支持 reasoning_effort(注入避免测试依赖真实模型名)
     * @param model           当前模型名(仅用于展示)
     * @return 面向用户的文案
     */
    public static String effortLine(String arg, java.util.function.Predicate<String> supportsChecker,
            String model) {
        boolean supported = supportsChecker.test(model);
        if (arg.isEmpty()) {
            String session = dev.jclaudecode.llm.ModelDialect.sessionEffort();
            String env = System.getenv("JCC_REASONING_EFFORT");
            String current = session != null ? "会话覆盖 " + session
                    : env != null && !env.isBlank() ? "环境变量 " + env.strip() : "未设置(不发送)";
            return "推理强度: " + current + ";模型 " + model
                    + (supported ? " " + effortDialectNote(model) : " 当前模型不支持该参数")
                    + "。调整: /effort <minimal|low|medium|high>,清除: /effort off";
        }
        if ("off".equalsIgnoreCase(arg)) {
            dev.jclaudecode.llm.ModelDialect.setSessionEffort(null);
            return "已清除会话推理强度覆盖" + (supported ? "(回落环境变量口径)" : "");
        }
        try {
            dev.jclaudecode.llm.ModelDialect.setSessionEffort(arg);
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
        return "已设置会话推理强度: " + arg.strip().toLowerCase(java.util.Locale.ROOT)
                + (supported ? "(" + effortDialectNote(model) + ",对模型 " + model + " 生效)"
                : "(注意: 模型 " + model + " 不支持该强度参数,该设置暂不生效)");
    }

    /**
     * 会话导出为 Markdown(notes/373,阶段十 G61):给归档/复盘用,不是给模型。
     *
     * <p>渲染口径:用户消息逐字,助手消息取文本块,工具调用/结果各一行摘要——
     * 工具输出的价值在"发生过什么",全文会让导出文件膨胀到没法读;
     * 要完整原始记录看会话 JSONL 本身(这才是无损源)。
     *
     * @param session  会话
     * @param cwd      项目目录(默认导出名的落点)
     * @param fileName 指定文件名;null 用默认 {@code jcc-export-<会话id>.md}
     * @return 实际写出的路径
     * @throws IOException 写文件失败
     */
    public static Path exportMarkdown(Session session, Path cwd, String fileName) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("# jcc 会话导出\n\n")
                .append("- 会话: ").append(session.sessionId()).append('\n')
                .append("- 导出时间: ").append(java.time.LocalDateTime.now()).append('\n')
                .append("- 消息数: ").append(session.messages().size()).append("\n\n");
        for (dev.jclaudecode.model.Message message : session.messages()) {
            sb.append("---\n\n");
            switch (message.role()) {
                case USER -> sb.append("## 用户\n\n");
                case ASSISTANT -> sb.append("## 助手\n\n");
                default -> sb.append("## ").append(message.role().apiName()).append("\n\n");
            }
            for (var block : message.content()) {
                if (block instanceof dev.jclaudecode.model.ContentBlock.Text text) {
                    sb.append(text.text()).append("\n\n");
                } else if (block instanceof dev.jclaudecode.model.ContentBlock.ToolUse use) {
                    sb.append("> **[工具调用] ").append(use.name()).append("**").append("\n\n");
                } else if (block instanceof dev.jclaudecode.model.ContentBlock.ToolResult result) {
                    sb.append("> [工具结果").append(result.isError() ? "(is_error)" : "").append("] ")
                            .append(previewForExport(result.content())).append("\n\n");
                } else if (block instanceof dev.jclaudecode.model.ContentBlock.Thinking thinking) {
                    sb.append("> [思考] ").append(previewForExport(thinking.thinking())).append("\n\n");
                } else if (block instanceof dev.jclaudecode.model.ContentBlock.Image image) {
                    // R477:有本地来源的图片导出为 markdown 链接(文件本就在磁盘上,引用不复制);
                    // 无来源(纯 base64 会话恢复)保持一行说明
                    if (image.sourcePath() != null && !image.sourcePath().isBlank()) {
                        sb.append("![图片](").append(image.sourcePath()).append(")\n\n");
                    } else {
                        sb.append("> [图片] ").append(image.mediaType()).append("\n\n");
                    }
                }
            }
        }
        String name = fileName == null || fileName.isBlank()
                ? "jcc-export-" + session.sessionId() + ".md" : fileName;
        // 越界防护(审查):resolve 不拦 ../ 与绝对路径,`/export ../../x` 能把 Markdown
        // 写到项目目录之外 —— /export 是 REPL 归档动作,不该成为任意路径写入口。
        // 第 24 批:非法路径字符(NUL / Windows * ? " 等)的 InvalidPathException 统一转
        // IOException,与越界拒绝同口径由 REPL/TUI 展示「导出失败: ...」,不再冒泡打断交互。
        Path cwdAbs = cwd.toAbsolutePath().normalize();
        Path target;
        try {
            Path requested = Path.of(name);
            if (requested.isAbsolute()) {
                throw new IOException("导出路径必须位于项目目录内,拒绝越界: " + name);
            }
            target = cwdAbs.resolve(requested).normalize();
        } catch (java.nio.file.InvalidPathException e) {
            throw new IOException("导出路径无效: " + name + " (" + e.getReason() + ")", e);
        }
        if (!target.startsWith(cwdAbs)) {
            throw new IOException("导出路径必须位于项目目录内,拒绝越界: " + name);
        }
        Files.createDirectories(target.getParent());
        Files.writeString(target, sb.toString(), StandardCharsets.UTF_8);
        return target;
    }

    /** 导出用的单行摘要:换行折叠,超 200 字符截断。 */
    private static String previewForExport(String content) {
        String line = (content == null ? "" : content).replace("\r", "").replace("\n", " ").strip();
        return line.length() > 200 ? dev.jclaudecode.tool.TruncateService.safeCut(line, 200) + "…" : line;
    }

    /**
     * 获取 git 上下文(notes/47 D1,包私有便于测试):
     * 分支名 + dirty 状态;git 不可用或非 git 仓库 → 空串(不报错)。
     * 启动时调用一次,不每轮调 git(D3)。
     *
     * @param cwd 工作目录
     * @return 形如 {@code "\nGit: branch=main dirty=true"} 或空串
     */
    static String gitContext(Path cwd) {
        try {
            String branch = runGit(cwd, "rev-parse", "--abbrev-ref", "HEAD");
            if (branch == null) return "";
            branch = branch.strip();
            if (branch.isEmpty()) return "";
            String status = runGit(cwd, "status", "--porcelain");
            boolean dirty = status != null && !status.strip().isEmpty();
            return "\nGit: branch=" + branch + " dirty=" + dirty;
        } catch (Exception e) {
            // git 不可用或非仓库 → 静默返回空串
            return "";
        }
    }

    /** git 子命令超时(秒):本方法在启动期被调用,卡住的 git 不能把整个 CLI 拖死。 */
    private static final long GIT_TIMEOUT_SECONDS = 10;

    /** git 输出捕获上限(字符):gitContext 只用首行分支名与判空,头部封顶即可防大仓库 status 撑内存。 */
    private static final int GIT_MAX_OUTPUT_CHARS = 16_384;

    private static String runGit(Path cwd, String... args) throws Exception {
        // 用 git -C <dir> 语法,不依赖 ProcessBuilder.directory (更可控,notes/47)
        // R523 修复:此前数组按 args.length + 2 分配,但 "git" / "-C" / dir 占 3 个槽,
        // arraycopy 从下标 3 起写 args —— 对任何 args 都越界,gitContext 自 round 46 起
        // 恒走 catch 返回空串(功能整体失效),而测试的 assumeTrue 把空串当环境依赖跳过,
        // 两边互相掩盖了 500+ 提交。测试侧已改为只在命令无法启动时跳过(不再是"结果不符预期就跳过")。
        String[] cmd = new String[args.length + 3];
        cmd[0] = "git";
        cmd[1] = "-C";
        cmd[2] = cwd.toString();
        System.arraycopy(args, 0, cmd, 3, args.length);
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        Process p = pb.start();
        // R512(审查 §4.2):此前 readAllBytes 抛异常时进程不会被销毁、waitFor 也没有超时 ——
        // 一次卡住的 git(索引锁 / 凭据交互提示 / 网络盘)会让 CLI **启动即永久挂起**,
        // 且没有任何 JCC_* 配置能规避(BashTool 有超时,这里此前没有)。
        // R517(整体审查):readAllBytes 必须先于 waitFor 的问题 —— readAllBytes 会阻塞到
        // EOF,git 活着不关 stdout 时 waitFor(10s) 根本执行不到,超时形同虚设。
        // 改为:主线程 waitFor(timeout) 兜底,读流挪到守护线程(与 TestsPassValidator 同口径)。
        // 第 14 批(OPEN-ITEMS §2.23):旧实现按 8KB 块各自 new String(...) 解码(多字节字符跨块乱码)
        // 且输出无上限;改走 ProcessOutputDrain.Head(InputStreamReader 增量解码 + 头部封顶)。
        dev.jclaudecode.tool.ProcessOutputDrain.Head out =
                new dev.jclaudecode.tool.ProcessOutputDrain.Head(GIT_MAX_OUTPUT_CHARS);
        Thread drain = Thread.ofVirtual().start(
                () -> out.drain(p.getInputStream(), StandardCharsets.UTF_8));
        try {
            if (!p.waitFor(GIT_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return null; // 超时按"拿不到 git 信息"处理;调用方已有静默降级
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            p.destroyForcibly();
            throw e;
        }
        drain.join(1000);
        String text = out.text();
        return p.exitValue() == 0 ? text : null;
    }

    private static final ObjectMapper META = new ObjectMapper();

    /** session_meta 首行(JSON):provider/model/createdAt/cwd(notes/14 D3 + notes/94 D1)。 */
    public static String metaFor(ChatProvider provider, Session session) {
        ObjectNode node = META.createObjectNode();
        node.put("type", "session_meta");
        node.put("sessionId", session.sessionId());
        node.put("provider", provider.info().id());
        node.put("model", provider.info().model());
        node.put("createdAt", Instant.now().toString());
        node.put("cwd", Path.of("").toAbsolutePath().normalize().toString());
        return node.toString();
    }

    /** 从会话 meta 读出模型(缺省 null)。 */
    static String metaModelOf(Session session) {
        String meta = session.meta();
        if (meta == null || meta.isBlank()) {
            return null;
        }
        try {
            JsonNode node = META.readTree(meta);
            String model = node.path("model").asText("");
            return model.isBlank() ? null : model;
        } catch (IOException e) {
            return null;
        }
    }

    /** 从会话 meta 读出创建目录(notes/94 D3:旧会话无该字段时返回 null)。 */
    static String metaCwdOf(Session session) {
        String meta = session.meta();
        if (meta == null || meta.isBlank()) {
            return null;
        }
        try {
            JsonNode node = META.readTree(meta);
            String cwd = node.path("cwd").asText("");
            return cwd.isBlank() ? null : cwd;
        } catch (IOException e) {
            return null;
        }
    }

    /** 目录一致性警告文本(notes/139 D1,包私有便于测试):meta 记录 cwd 与传入 cwd 不同→警告;匹配或无 cwd→null。 */
    static String cwdMismatchWarning(Session session, Path cwd) {
        String metaCwd = metaCwdOf(session);
        if (metaCwd == null || metaCwd.equals(cwd.toAbsolutePath().normalize().toString())) {
            return null;
        }
        return "[提示] 该会话创建于 " + metaCwd + ",当前目录不同,注意工具路径均基于当前目录";
    }

    /** 会话龄(天)(notes/107 D1):按文件最后修改时间计算;文件不可读时返回 0。 */
    static long sessionAgeDays(Path transcriptFile) {
        try {
            return (System.currentTimeMillis() - Files.getLastModifiedTime(transcriptFile).toMillis()) / 86_400_000L;
        } catch (IOException e) {
            return 0L;
        }
    }

    /**
     * 权限确认:
     * - bypass → 全放行;
     * - headless(reader == null)→ 安全默认拒绝(写操作会以 is_error 回给模型);
     * - 交互 → 逐条询问(reader 与主输入共用,防止缓冲区抢读)。
     */
    static Approver approverFor(boolean bypass, BufferedReader reader) {
        if (bypass) {
            System.err.println("⚠ 警告:--dangerously-skip-permissions,写文件与命令不再逐一确认!");
            return Approver.alwaysAllow();
        }
        if (reader == null) {
            return Approver.alwaysDeny();
        }
        return new Approver() {
            @Override
            public boolean confirm(ToolSpec spec, JsonNode input) {
                return choose(spec, input) != Approver.PermissionChoice.DENY;
            }

            @Override
            public Approver.PermissionChoice choose(ToolSpec spec, JsonNode input) {
                boolean bash = "Bash".equals(spec.name());
                System.err.print("  允许执行 " + spec.name() + "? [y=允许一次 / s=本次会话"
                        + (bash ? " / p=永久允许(写入项目设置)" : "") + " / n=拒绝] ");
                System.err.flush();
                try {
                    String line = reader.readLine();
                    if (line == null) {
                        return Approver.PermissionChoice.DENY;
                    }
                    String answer = line.strip().toLowerCase(Locale.ROOT);
                    return decodePermissionAnswer(answer, bash);
                } catch (IOException e) {
                    return Approver.PermissionChoice.DENY;
                }
            }
        };
    }

    /**
     * 权限提示的答案 → 处置(纯函数,REPL 专用;TUI 走单键分支,见
     * {@code Fullscreen.resolvePermissionIfPending})。
     *
     * <p><b>为什么抽成纯函数</b>:这段映射原先内嵌在交互循环里,只能靠喂 reader 驱动整条
     * 链路才能验 —— 实际上没有任何测试覆盖它(R539 复审实测:tui 与 cli 的权限提示都是
     * 0 覆盖)。抽出来之后可以逐条锁定,包括"空行"这种最容易被忽略的分支。
     *
     * <p><b>空行为什么是拒绝</b>:R539 之前这里写作 {@code case "y","yes",""} —— 误按
     * 回车会直接授权,而提示文案 {@code [y=允许一次 / s=本次会话 / p=永久 / n=拒绝]}
     * 根本没提空行代表什么。这与 TUI 侧(无法识别的键一律 DENY)不一致,且违反
     * "默认拒绝"。现统一为:只有明确表达的 y/yes 才算允许。
     *
     * <p>永久允许仅限 Bash(文件修改只到会话,notes/04 §1);对非 Bash 传 p 视为拒绝。
     *
     * @param answer 已 strip + 小写的用户输入(调用方负责归一化)
     * @param bash   是否为 Bash 工具(决定 p/forever 是否有效)
     * @return 处置;无法识别一律 {@link Approver.PermissionChoice#DENY}
     */
    static Approver.PermissionChoice decodePermissionAnswer(String answer, boolean bash) {
        return switch (answer == null ? "" : answer) {
            case "s", "session" -> Approver.PermissionChoice.ALLOW_SESSION;
            case "p", "forever" -> bash ? Approver.PermissionChoice.ALLOW_FOREVER : Approver.PermissionChoice.DENY;
            case "y", "yes" -> Approver.PermissionChoice.ALLOW_ONE;
            default -> Approver.PermissionChoice.DENY;
        };
    }

    /**
     * 当前 provider 是否为 Anthropic 形态(notes/327,轮7):/models 拉取时决定
     * 鉴权头(x-api-key vs Bearer)与默认端点。
     */
    /** provider 是否 Anthropic 风格(JCC_PROVIDER 判定;TUI /models 与 REPL 同口径,notes/348)。 */
    public static boolean isAnthropicProvider() {
        String which = System.getenv("JCC_PROVIDER");
        if (which == null || which.isBlank()) {
            return true; // 默认 anthropic
        }
        String p = which.trim().toLowerCase(Locale.ROOT);
        return p.equals("anthropic") || p.equals("claude");
    }

    /**
     * /model 输入处理(notes/14 D2):无参打印当前模型并返回原 provider;
     * 有参时构建新 provider(可能抛 RuntimeException:密钥缺失等)。
     */
    static ChatProvider handleModelInput(ChatProvider current, String input, PrintStream out) {
        String modelName = input.equals("/model") ? null : input.substring("/model ".length()).strip();
        if (modelName == null || modelName.isEmpty()) {
            out.println("当前模型: " + current.info().displayName());
            out.println("用法: /model <模型名> 切换模型(会话与历史保留)");
            out.println("提示: /compact 压缩上下文 | /init 初始化项目 | /theme 切换主题(两端可用并持久化)");
            // 可用模型列表(notes/86 D1):帮用户快速选择
            out.println("可用模型: claude-sonnet-4-6 / gpt-4o-mini");
            return current;
        }
        // 有参时切换模型(notes/73)。批次 7 §2.13:改走 providerForRun —— 它生产默认是
        // Providers.fromEnv,行为逐字不变;复用既有 provider 工厂缝隙,让 "/model 切换会重建
        // 主 loop" 这条产品行为能在测试里被确定性触发(否则测试进程内无密钥,fromEnv 必抛)。
        return providerForRun(modelName);
    }
    /**
     * 连接 .mcp.json 配置的全部 MCP server 并注册其工具(notes/15 §6)。
     * 单 server 失败 → 警告跳过,不崩(FR-53);headless(-p)不连。
     * 返回连接列表,调用方负责退出时 close。
     */
    static List<McpClient> connectMcp(Path cwd, ToolRegistry tools) {
        List<McpClient> clients = new ArrayList<>();
        // R470:同名 server 告警——工具名前缀 = serverName,同名前缀互相覆盖
        java.util.Set<String> seenNames = new java.util.HashSet<>();
        for (McpConfig.Server server : McpConfig.loadServers(cwd)) {
            if (!seenNames.add(server.name())) {
                System.err.println("[警告] 存在多个同名 MCP server \"" + server.name()
                        + "\",后注册的会覆盖先注册的工具;请在 .mcp.json 里改名区分");
            }
            try {
                McpClient client = McpClient.connect(Transports.forServer(server), server.name());
                for (McpClient.ToolSpec tool : client.tools()) {
                    McpTool.registerWarnOnCollision(tools, server.name(),
                            new McpTool(client, tool));
                }
                // R469:server 推送 tools/list_changed → 重拉并替换本 server 的注册
                client.onToolsChanged(() -> {
                    try {
                        client.tools().forEach(t ->
                                McpTool.unregister(tools, server.name(), t.name()));
                        for (McpClient.ToolSpec tool : client.refreshTools()) {
                            McpTool.registerWarnOnCollision(tools, server.name(),
                                    new McpTool(client, tool));
                        }
                    } catch (Exception ignored) {
                        // 刷新失败保留旧注册(drainPush 已打日志)
                    }
                });
                // resources/prompts 包装工具(FR-54 / ADR-010):capability 声明才注册
                if (client.hasResources()) {
                    McpTool.registerWarnOnCollision(tools, server.name(),
                            new McpResourceTool(client));
                }
                if (client.hasPrompts()) {
                    McpTool.registerWarnOnCollision(tools, server.name(),
                            new McpPromptTool(client));
                }
                clients.add(client);
                System.err.println("MCP 已连接: " + server.name() + " (" + client.tools().size() + " 工具"
                        + (client.hasResources() ? " + resources" : "")
                        + (client.hasPrompts() ? " + prompts" : "") + ")");
            } catch (Exception e) {
                System.err.println("[警告] MCP server 连接失败,已跳过: " + server.name() + " — " + e.getMessage());
            }
        }
        return clients;
    }

    static void closeMcp(List<McpClient> clients) {
        for (McpClient client : clients) {
            try {
                client.close();
            } catch (Exception ignored) {
                // 退出清理,失败忽略
            }
        }
    }

    /**
     * 交互输入历史实例(notes/281 G50,round 344):仅真实交互(System.console 存在且
     * 非 headless 测试注入)启用持久化;管道/headless/测试注入的 reader 一律 disabled()
     * 零操作——历史只该记真人敲的命令,不该记脚本喂的行。
     */
    private static dev.jclaudecode.cli.InputHistory interactiveHistory(BufferedReader reader) {
        if (reader == null || System.console() == null) {
            return dev.jclaudecode.cli.InputHistory.disabled();
        }
        return dev.jclaudecode.cli.InputHistory.defaultHistory();
    }

    /**
     * headless 执行(notes/333):输出形态全部交给 {@link HeadlessOutput},
     * 本方法只负责跑循环与退出码映射。
     * 保留旧的二参重载给既有测试与调用方使用(等价于 json 格式)。
     */
    static int headless(AgentLoop loop, String prompt) {
        return headless(loop, prompt,
                new HeadlessOutput(FORMAT_JSON, System.out, null, null, List.of()));
    }

    static int headless(AgentLoop loop, String prompt, HeadlessOutput out) {
        return headless(loop, prompt, out, null);
    }

    /**
     * headless 执行:输出形态交给 {@link HeadlessOutput},结构化校验交给
     * {@link JsonSchemaGuard},本方法只负责跑循环与退出码映射。
     *
     * @param jsonSchema 非 null 时校验模型输出是否符合该 JSON Schema
     */
    static int headless(AgentLoop loop, String prompt, HeadlessOutput out, String jsonSchema) {
        try {
            out.init();
            AgentLoop.TurnResult result = loop.runOnce(prompt, out::text);
            if (jsonSchema != null) {
                String violation = JsonSchemaGuard.validate(result.finalText(), jsonSchema);
                if (violation != null) {
                    out.error("结构化输出不符合 --json-schema: " + violation);
                    return 5;
                }
            }
            out.result(result.finalText(), result.stopReason(), result.toolTurns());
            // 退出码是 CI 契约(notes/333/337/339):2=轮数用尽,4=超成本预算,5=结构化输出不合规
            return switch (String.valueOf(result.stopReason())) {
                case "max_turns" -> 2;
                case "budget_exceeded" -> 4;
                default -> 0;
            };
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            out.error("中断");
            return 130;
        } catch (Exception e) {
            out.error(String.valueOf(e.getMessage()));
            return 1;
        }
    }

    /** 工具名清单(system/init 事件与 /status 复用);取不到契约时降级为空列表。 */
    static List<String> toolNames(ToolRegistry tools) {
        try {
            return tools.specs().stream().map(ToolSpec::name).sorted().toList();
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    /**
     * 共享 REPL 循环(notes/33 D4):interactive 与 resume 共用同一循环体,
     * 差异只有"是否支持 /plan 切换与轮末审批"({@code planFeatures})。
     * 连接 MCP 由本方法负责,finally 统一关闭;异常上抛,由调用方按模式处理。
     *
     * @param provider      初始 provider;/model 切换时内部重建并沿用
     * @param planFeatures  交互路径 true:支持 /plan 切换 + plan 轮末审批;resume 路径 false
     * @return 正常退出返回 0;退出由异常或 break 触发
     * @throws InterruptedException 用户中断(交互路径:回到输入态;resume 路径:130)
     * @throws IOException          交互循环中的模型/网络/会话错误
     */
    static int runRepl(
            ChatProvider provider, ToolRegistry tools, PermissionGate gate, Approver approver,
            Session session, Path cwd, ToolObserver observer, String systemPrompt,
            BufferedReader reader, PrintStream out, boolean ansi, boolean planFeatures)
            throws IOException, InterruptedException {
        // 批次 7 §2.13:无顶层装配的调用方(既有测试/单 loop)自行加载一次会话级实例,
        // 与"顶层加载一次再贯穿"等价;旧 12 参签名与行为保持不变。
        return runRepl(provider, tools, gate, approver, session, cwd, observer, systemPrompt,
                reader, out, ansi, planFeatures, dev.jclaudecode.tool.Hooks.load(cwd));
    }

    /**
     * 批次 7 §2.13 会话级重载:整个 REPL 复用同一个 {@code sessionHooks} —— 主 loop、
     * /model 重建、UserPromptSubmit、重注册 TaskTool 全部共用,不再各自 Hooks.load(cwd)。
     * 显式 13 参由 interactive / resumeSession 传入顶层共享实例,避免 wrapper 再读一遍。
     */
    static int runRepl(
            ChatProvider provider, ToolRegistry tools, PermissionGate gate, Approver approver,
            Session session, Path cwd, ToolObserver observer, String systemPrompt,
            BufferedReader reader, PrintStream out, boolean ansi, boolean planFeatures,
            dev.jclaudecode.tool.Hooks sessionHooks)
            throws IOException, InterruptedException {
        AgentLoop loop = newLoop(provider, tools, gate, approver, session, cwd, observer,
                systemPrompt, sessionHooks);
        List<McpClient> mcpClients = connectMcp(cwd, tools);
        // UserPromptSubmit hook(notes/382,阶段十一 G70):输入进模型前的最后一道闸。
        // 批次 7 起直接用 sessionHooks,不再 Hooks.load(cwd)(此前每次 runRepl 都多读一遍配置)
        // Goal 持续执行(notes/328,轮8):验证命令来自 JCC_GOAL_VALIDATE_CMD(用户显式配置,
        // 模型不可注入);未配置时用 noop 验证器(模型自证完成)
        String validateCmd = System.getenv("JCC_GOAL_VALIDATE_CMD");
        dev.jclaudecode.tool.GoalValidator goalValidator = validateCmd != null && !validateCmd.isBlank()
                ? new dev.jclaudecode.tool.TestsPassValidator(validateCmd, cwd)
                : dev.jclaudecode.tool.GoalValidator.noop();
        GoalRunner goalRunner = new GoalRunner(loop, tools, goalValidator, out::println);
        // 输入历史(notes/281 G50,round 344):默认持久化 ~/.jcc/history;12 参旧签名(测试
        // headless 路径)经 disabled() 零操作——测试面(CliReplTest StringReader 注入)不变
        dev.jclaudecode.cli.InputHistory history = interactiveHistory(reader);
        try {
            while (true) {
                // Session 自动分段提示(notes/70 D2 + notes/96):行数超阈值(JCC_SESSION_MAX_LINES,默认500)时建议压缩
                long lineCount = session.messages().size() + session.compactions().size();
                long maxLines = parseLongOr(System.getenv("JCC_SESSION_MAX_LINES"), 500);
                if (maxLines > 0 && lineCount > maxLines) {
                    out.println("[会话已达 " + lineCount + " 条记录(阈值 " + maxLines + "),建议 /compact 压缩上下文]");
                }
                out.println();
                out.print("你> ");
                out.flush();
                String line = reader.readLine();
                if (line == null) {
                    out.println();
                    break;
                }
                // R458:行尾反斜杠续行——REPL 的 readLine 一次一行,粘贴多行会逐行
                // 立即执行;显式以 \ 结尾表示未完待续,拼接为一条输入(尾 \ 本身不进 prompt)
                StringBuilder multiline = new StringBuilder(line);
                while (multiline.toString().endsWith("\\")) {
                    multiline.setLength(multiline.length() - 1);
                    out.print("...> ");
                    out.flush();
                    String cont = reader.readLine();
                    if (cont == null) {
                        multiline.append('\\');
                        break;
                    }
                    multiline.append('\n').append(cont);
                }
                String input = multiline.toString().strip();
                if (input.isEmpty()) {
                    out.println("[请输入任务描述,如 \"看看这个仓库结构\"]");
                    continue;
                }
                if (input.equals("/help")) {
                    // 命令索引(notes/380,双端拉平):TUI 一直有 /help,REPL 此前只能靠启动 --help
                    help(out);
                    continue;
                }
                if (input.equals("/history")) {
                    // 输入历史回看(notes/281 G50,round 344):最近 20 条,时间正序
                    var recent = history.recent(dev.jclaudecode.cli.InputHistory.DEFAULT_RECENT);
                    if (recent.isEmpty()) {
                        out.println("[暂无历史记录]");
                    } else {
                        out.println("最近 " + recent.size() + " 条输入(时间正序):");
                        for (int i = 0; i < recent.size(); i++) {
                            out.println("  " + (i + 1) + ". " + recent.get(i));
                        }
                    }
                    continue;
                }
                if (input.equals("exit") || input.equals("/exit") || input.equals("quit")
                        || input.equals("/quit")) {
                    // /quit 是 TUI 的 /exit 别名;REPL 也接受,避免落到“未知命令”或发给模型
                    break;
                }
                // Goal 持续执行(notes/328,轮8):/goal 全部子命令在普通对话前拦截;
                // goal 活跃时普通输入被拦下(防误发对话打断迭代),只允许 /goal 控制与 exit
                if (input.equals("/goal") || input.startsWith("/goal ")) {
                    if (goalRunner.handle(input)) {
                        continue;
                    }
                }
                if (goalRunner.active()) {
                    out.println("[目标模式进行中,普通输入已拦截] " + goalRunner.statusLine()
                            + "\n可用: /goal status|pause|resume|stop(退出程序请输 exit)");
                    continue;
                }
                if (input.equals("/clear")) {
                    // /clear(notes/304 D2,round 368):清空会话上下文,转写文件重置(meta 行保留)
                    try {
                        session.reset();
                        out.println("会话已清空(上下文与转写文件已重置,历史压缩点已丢弃)");
                    } catch (IOException e) {
                        out.println("[清空失败] " + e.getMessage());
                    }
                    continue;
                }
                if (input.equals("/rewind") || input.startsWith("/rewind ")) {
                    // /rewind(notes/322,round 382):回退最近 N 轮用户输入及其全部产物,与 TUI 同口径
                    String arg = input.equals("/rewind") ? "" : input.substring("/rewind ".length()).strip();
                    int turns;
                    try {
                        turns = arg.isEmpty() ? 1 : Integer.parseInt(arg);
                    } catch (NumberFormatException e) {
                        out.println("[用法] /rewind [N](N 为要回退的用户输入轮数,默认 1)");
                        continue;
                    }
                    if (turns <= 0) {
                        out.println("[N 必须为正整数]");
                        continue;
                    }
                    try {
                        int removed = session.rewindTurns(turns);
                        out.println(removed == 0 ? "(无可回退的轮次)"
                                : "[已回退 " + turns + " 轮,删除 " + removed + " 条消息]");
                    } catch (IOException e) {
                        out.println("[回退失败] " + e.getMessage());
                    }
                    continue;
                }
                if (input.equals("/restore") || input.startsWith("/restore ")) {
                    // /restore(notes/367,阶段十 G56):把文件回滚到某次 Edit/Write 之前;
                    // 与 /rewind 正交——/rewind 回会话消息,/restore 回文件内容
                    String arg = input.equals("/restore") ? "" : input.substring("/restore ".length()).strip();
                    if (arg.isEmpty()) {
                        out.println(loop.checkpoints().list());
                        continue;
                    }
                    int seq;
                    try {
                        seq = Integer.parseInt(arg);
                    } catch (NumberFormatException e) {
                        out.println("[用法] /restore(列出检查点)或 /restore <编号>");
                        continue;
                    }
                    try {
                        out.println(loop.checkpoints().restore(seq));
                    } catch (IllegalArgumentException | dev.jclaudecode.tool.ToolException
                            | IOException e) {
                        out.println("[恢复失败] " + e.getMessage());
                    }
                    continue;
                }
                if (input.equals("/diff") || input.startsWith("/diff ")) {
                    // 会话视角变更预览(notes/384,阶段十一 G72):数据源=检查点基线快照,只读;
                    // 与 git diff 的分工写在 ChangeDiff 类注释里(这里回答"这段会话改了什么")
                    String diffTarget = input.equals("/diff") ? ""
                            : input.substring("/diff ".length()).strip();
                    // R542(P1-1)：补 catch，与同文件 /restore(:1174-1179) 同口径。
                    // 此前 /diff 的异常一路无人接（runRepl 只有 finally），一条普通输入
                    // 就能把交互进程敲崩；ChangeDiff.normalize 现已不抛，这层是纵深防御。
                    try {
                        out.println(diffTarget.isEmpty()
                                ? dev.jclaudecode.tool.ChangeDiff.render(cwd, loop.checkpoints())
                                : dev.jclaudecode.tool.ChangeDiff.renderFile(cwd, loop.checkpoints(), diffTarget));
                    } catch (RuntimeException e) {
                        // ChangeDiff 不声明 IOException（内部已把 IO 失败降级成可读文本），
                        // 这里只接未检查异常；与 /restore 的口径一致
                        out.println("[diff 失败] " + e.getMessage());
                    }
                    continue;
                }
                if (input.equals("/todo")) {
                    // /todo(notes/372,阶段十 G58):查看任务清单(维护由模型经 Todo 工具负责)
                    out.println(new dev.jclaudecode.tool.TodoStore(cwd).render());
                    continue;
                }
                if (input.equals("/effort") || input.startsWith("/effort ")) {
                    // /effort(notes/376,阶段十 G62):会话内调推理强度(OpenAI o 系/gpt-5 的
                    // reasoning_effort;Anthropic thinking 预算留候选池)。无参=查看当前口径
                    String arg = input.equals("/effort") ? "" : input.substring("/effort ".length()).strip();
                    out.println(effortLine(arg, Cli::modelSupportsEffort,
                            provider.info().model()));
                    continue;
                }
                if (input.equals("/tasks") || input.startsWith("/tasks ")) {
                    // /tasks(notes/374,阶段十 G59):无参=列表(新→旧,含运行状态与日志路径);
                    // R462:kill <n>=终止后台任务(审查清理:此前无参列表在这里重复出现两次,
                    // 第二个 if 里的 equals 分支永不可达)
                    String tasksArg = input.equals("/tasks") ? "" : input.substring("/tasks ".length()).strip();
                    if (tasksArg.startsWith("kill")) {
                        String num = tasksArg.substring("kill".length()).strip();
                        try {
                            out.println(new dev.jclaudecode.tool.BackgroundTasks(cwd).kill(Integer.parseInt(num)));
                        } catch (NumberFormatException e) {
                            out.println("[/tasks] 用法: /tasks kill <编号>");
                        }
                        continue;
                    }
                    out.println(new dev.jclaudecode.tool.BackgroundTasks(cwd).list());
                    continue;
                }
                if (input.equals("/trust-hooks") || input.equals("/trust-hooks confirm")) {
                    // R488:授权项目层 hooks(审查 P1 修复:两步制——先预览原文不落账,
                    // 确认可信后 /trust-hooks confirm 才写台账)
                    out.println(input.endsWith("confirm")
                            ? handleTrustHooksConfirm(cwd) : handleTrustHooks(cwd));
                    continue;
                }
                if (input.equals("/trust-mcp") || input.equals("/trust-mcp confirm")) {
                    // R489:与 /trust-hooks 同款两步制
                    out.println(input.endsWith("confirm")
                            ? handleTrustMcpConfirm(cwd) : handleTrustMcp(cwd));
                    continue;
                }
                if (input.equals("/sessions") || input.startsWith("/sessions ")) {
                    // R460/461:会话管理(列表/rename/rm/find)
                    out.println(handleSessions(cwd,
                            input.equals("/sessions") ? "" : input.substring("/sessions ".length())));
                    continue;
                }
                if (input.equals("/cleanup") || input.startsWith("/cleanup ")) {
                    // R493:会话目录垃圾清理(只读报告为主,apply 才真删)
                    out.println(handleCleanup(
                            input.equals("/cleanup") ? "" : input.substring("/cleanup ".length())));
                    continue;
                }
                if (input.equals("/export") || input.startsWith("/export ")) {
                    // /export(notes/373,阶段十 G61):会话导出为 Markdown(给归档/复盘,不是给模型)
                    String arg = input.equals("/export") ? "" : input.substring("/export ".length()).strip();
                    try {
                        Path exported = exportMarkdown(session, cwd, arg.isEmpty() ? null : arg);
                        out.println("已导出: " + exported + "(" + Files.size(exported) + " 字节)");
                    } catch (IOException e) {
                        out.println("[导出失败] " + e.getMessage());
                    }
                    continue;
                }
                if (input.equals("/models") || input.startsWith("/models ")) {
                    // 模型发现(notes/327,轮7,学自 soloncode-ref ModelSpecService"远程拉取+失败不影响主流程"):
                    // 无参=从端点拉可用模型列表;有参=转 /model <id> 复用既有切换链路(meta/loop/task 跟随)
                    String arg = input.equals("/models") ? "" : input.substring("/models ".length()).strip();
                    if (!arg.isEmpty()) {
                        input = "/model " + arg;
                    } else {
                        boolean anthropic = isAnthropicProvider();
                        String base = anthropic ? System.getenv("ANTHROPIC_BASE_URL") : System.getenv("OPENAI_BASE_URL");
                        String key = anthropic ? System.getenv("ANTHROPIC_API_KEY") : System.getenv("OPENAI_API_KEY");
                        try {
                            java.util.List<String> ids = dev.jclaudecode.llm.ModelDiscovery.list(base, key, anthropic);
                            if (ids.isEmpty()) {
                                out.println("(端点未返回任何模型)");
                            } else {
                                out.println("可用模型(" + ids.size() + "):");
                                for (String id : ids) {
                                    out.println("  " + id);
                                }
                                out.println("切换: /models <模型名>(等效 /model <模型名>)");
                            }
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            out.println("[拉取被中断] /model <名> 手工切换仍可用");
                        } catch (IOException e) {
                            out.println("[拉取失败] " + e.getMessage() + " — /model <名> 手工切换仍可用");
                        } catch (RuntimeException e) {
                            // R544(P1-2 同族)：TUI 侧 hModels 接的是 catch (Exception)
                            // （Fullscreen:968），REPL 侧窄一档就是双端口径漂移；未检查异常不得出循环。
                            out.println("[拉取出错] " + e.getClass().getSimpleName() + ": " + e.getMessage()
                                    + " — /model <名> 手工切换仍可用");
                        }
                        continue;
                    }
                }
                if (input.equals("/model") || input.startsWith("/model ")) {
                    ChatProvider switched;
                    try {
                        switched = handleModelInput(provider, input, out);
                    } catch (RuntimeException e) {
                        out.println("[切换失败] " + e.getMessage());
                        continue;
                    }
                    if (switched != provider) {
                        provider = switched;
                        try {
                            session.writeMeta(metaFor(provider, session));
                            // 批次 7 §2.13:/model 重建复用同一会话级 Hooks —— 不重新 load、
                            // 不重复 fire(sessionStart 实例级幂等),产品行为(重建 loop)保持不变
                            loop = newLoop(provider, tools, gate, approver, session, cwd, observer,
                                    systemPrompt, sessionHooks);
                            // 子代理跟随新模型(notes/324,轮4):同名覆盖重注册,TaskTool 换绑新 provider
                            registerTaskTool(tools, gate, cwd, provider, sessionHooks);
                            // R508(审查 §3.5):GoalRunner 持的是旧 loop,必须一并重建 —— 否则
                            // /model 之后 /goal 迭代仍走切换前的 provider/模型(TUI 侧早已置 null,
                            // REPL 此前漏了,属双端漂移)。
                            goalRunner = new GoalRunner(loop, tools, goalValidator, out::println);
                            out.println("[已切换模型] " + provider.info().displayName());
                            // token 百分比(notes/73 D1):切换后显示当前 token 用量
                            String tokenInfo = dev.jclaudecode.loop.TokenEstimator.statusText(session.messages(), 200_000);
                            out.println(tokenInfo);
                        } catch (IOException e) {
                            out.println("[切换失败] " + e.getMessage());
                        }
                    } else {
                        // /model 无参(notes/115 D1):handleModelInput 已打印模型信息,这里补 token 用量
                        out.println(dev.jclaudecode.loop.TokenEstimator.statusText(session.messages(), 200_000));
                    }
                    continue;
                }
                if (input.equals("/compact") || input.startsWith("/compact ")) {
                    // 手动全量压缩(FR-31,v0.2);成功后输出前后 token 统计(notes/44 D3)
                    // 自定义指示(notes/383,阶段十一 G71):/compact <要求> 让摘要侧重用户关心的事
                    String compactHint = input.equals("/compact") ? null
                            : input.substring("/compact ".length()).strip();
                    // R544(P1-2)：补 catch。同一个 fullCompactNow 调用，TUI 侧接两层
                    // （InterruptedException + RuntimeException，Fullscreen:906/909），REPL 侧一个都没接；
                    // 而 Main 明确不做顶层兜底、interactive() 只接 InterruptedException/IOException ——
                    // 用户按一次 /compact 就可能丢掉整个交互会话（与同文件 /restore、/diff 同纪律）。
                    try {
                        var stats = loop.fullCompactNow(compactHint);
                        if (stats == null) {
                            out.println("[无需压缩或压缩失败,继续对话]");
                        } else {
                            out.println("[已压缩] " + stats.beforeTokens() + " → " + stats.afterTokens()
                                    + " token(省 " + stats.savedPct() + "%)");
                            if (stats.beforeSummary() != null && !stats.beforeSummary().isBlank()) {
                                out.println("  前: " + stats.beforeSummary());
                            }
                            if (stats.summary() != null && !stats.summary().isBlank()) {
                                out.println("  后: " + stats.summary());
                            }
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        out.println("[压缩已中断,继续对话]");
                    } catch (RuntimeException e) {
                        out.println("[压缩出错] " + e.getClass().getSimpleName() + ": " + e.getMessage());
                    }
                    continue;
                }
                if (input.equals("/init")) {
                    // 初始化脚手架(FR-09 / round 35 / notes/36):创建 .jcc/settings.json + .mcp.json 模板
                    handleInitCommand(cwd, out);
                    continue;
                }
                if (input.equals("/theme") || input.startsWith("/theme ")) {
                    // 主题设置(notes/380,双端拉平):TUI 端切配色并即时重绘;REPL(区块模式)端
                    // 没有调色板可换,但同样能读/写项目 settings.json——让用户在哪一端都能设好主题
                    String arg = input.equals("/theme") ? null : input.substring("/theme ".length()).strip();
                    if (arg == null || arg.isBlank()) {
                        String current = dev.jclaudecode.tui.Fullscreen.themeName(
                                dev.jclaudecode.tui.Palette.from(
                                        dev.jclaudecode.JccPaths.projectSettingsForRead(cwd)));
                        out.println("当前主题: " + current + "(可选 plain | default;TUI 内切换即时生效)");
                    } else if (normalizeTheme(arg) == null) {
                        out.println("[未知主题] " + arg + "(支持: plain | default)");
                    } else {
                        String name = normalizeTheme(arg);
                        out.println("[已设置主题 " + name + "]"
                                + (persistTheme(cwd, name) ? " 已保存到 settings.json"
                                : " 保存失败(仅本进程有效)"));
                    }
                    continue;
                }
                if (input.equals("/usage")) {
                    // 用量与成本(notes/337):累计口径见 UsageTracker(实测/估算分列)
                    out.println(loop.usageTracker().summary());
                    continue;
                }
                if (input.equals("/audit") || input.startsWith("/audit ")) {
                    // R506:权限审计查看(默认只读;近 N 条/verdict 过滤)
                    out.println(handleAudit(input.equals("/audit")
                            ? "" : input.substring("/audit ".length()).strip()));
                    continue;
                }
                if (input.equals("/mcp")) {
                    // R514:MCP 连接面板(本作用域持有 mcpClients,信息全)
                    out.println(handleMcpPanel(tools, mcpClients));
                    continue;
                }
                if (input.equals("/mode") || input.startsWith("/mode ")) {
                    // 权限模式(notes/338):default / acceptEdits / sandbox
                    out.println(applyMode(gate,
                            input.equals("/mode") ? null : input.substring("/mode ".length()).strip()));
                    continue;
                }
                if (input.equals("/doctor") || input.startsWith("/doctor ")) {
                    // 环境自检(notes/381,阶段十一 G68):静态项不出网;`/doctor net` 才显式
                    // 追加一次模型列表拉取作为连通性验证——是否出网由用户决定,不偷偷联网
                    var items = doctorItems(cwd, provider, connectedMcpServers(tools));
                    String sub = input.length() > "/doctor".length()
                            ? input.substring("/doctor".length()).strip() : "";
                    if (sub.equals("net")) {
                        items.add(Doctor.connectivity(baseUrlForProvider(), apiKeyForProvider(),
                                isAnthropicProvider()));
                    } else if (!sub.isEmpty()) {
                        out.println("用法: /doctor(静态自检)/doctor net(追加端点连通性检查)");
                        continue;
                    }
                    out.println(Doctor.render(items));
                    continue;
                }
                if (input.equals("/status")) {
                    // 状态一览(notes/193 D1,round 251):对齐官方 /status 最小集
                    printStatus(provider, session, gate, planFeatures, out);
                    // goal 进度(notes/354,轮29):目标模式进行中时补一行(与 TUI header 常驻段同源 progressTag)
                    if (goalRunner.active()) {
                        out.println("  goal: " + goalRunner.statusLine());
                    }
                    continue;
                }
                if (planFeatures && input.equals("/plan")) {
                    // plan 模式切换(ADR-003 round 25 / notes/25):规划(只读)↔ 执行;
                    // bypass 互斥(ADR-003 D6)。语义收敛到 Fullscreen.planToggle(notes/211 G29,
                    // round 275):与 TUI /plan 单一口径,PlanToggleTest 4 例守护同样覆盖 REPL 路径。
                    boolean now = !gate.isPlanMode();
                    String notice = dev.jclaudecode.tui.Fullscreen.planToggle(gate, now);
                    out.println(notice);
                    continue;
                }
                if (!planFeatures && input.equals("/plan")) {
                    // resume 路径不启用 plan 切换/轮末审批(planFeatures=false)。
                    // 明确解释,而不是落入“未知命令”或发给模型。
                    out.println("[/plan] resume 模式不支持 plan 切换;请用交互模式启动后再 /plan");
                    continue;
                }
                // 自定义命令展开(notes/325,轮5):内置命令全部未命中后,查 commands/<name>.md;
                // 命中则以展开后的正文作为用户消息发送。
                // R531(第 4 批复审 P2):未命中的“/xxx”必须提示,不能原样发给模型
                // (此前 /nope 会白烧一个回合并污染转写;TUI 早已有等价兜底)。
                String expanded = Skills.expandCommand(input, cwd);
                if (expanded == null && input.startsWith("/")) {
                    String word = input.split("\\s+", 2)[0];
                    out.println("[未知命令] " + word + "(输入 /help 查看可用命令)");
                    continue;
                }
                String effective = expanded != null ? expanded : input;
                // @文件引用展开(notes/373,阶段十 G61):存在的文件就地注入引用块,
                // 无命中时逐字不变(防误伤邮箱等 @ 字样)
                // @文件/@图片展开(notes/373 / notes/385):文本引用注入正文,图片走附件通道——
                // 把截图 base64 灌进文本毫无意义,模型要的是能"看"的图
                AtMention.Expanded mention = AtMention.expandWithImages(cwd, effective);
                effective = mention.text();
                for (String warning : mention.warnings()) {
                    out.println("[附件] " + warning);
                }
                // UserPromptSubmit hook(notes/382):exit 2 拒绝本次输入(理由给用户看),
                // stdout 作为附加上下文拼在输入之后;两侧都不改变"没配 hook 时逐字不变"
                var verdict = sessionHooks.onUserPromptSubmit(effective);
                if (verdict.blocked()) {
                    out.println("[已被 UserPromptSubmit hook 拒绝] " + verdict.blockReason());
                    continue;
                }
                if (verdict.extraContext() != null) {
                    effective = effective + "\n\n" + verdict.extraContext();
                }
                // 输入历史只记非命令输入(与 TUI 同口径):此前在分发前 append,
                // 会把 /help /status 等命令也写进历史,污染 /history 与上翻键。
                history.append(input);
                out.println(Tui.userHeader(ansi));
                out.println(effective);
                out.println(Tui.assistantHeader(ansi));
                AgentLoop.TurnResult result = loop.runOnce(effective, mention.images(),
                        text -> out.print(Tui.stripAnsi(text)));
                out.println();
                out.println(Tui.sep(ansi));
                // R463:轮末后台任务完成通知(.notified 标记防重复;fail-soft)
                try {
                    String notice = new dev.jclaudecode.tool.BackgroundTasks(cwd).finishedNotice();
                    if (notice != null) {
                        out.println("[后台] " + notice.replace("\n", "\n[后台] "));
                    }
                } catch (Exception ignored) {
                    // 通知失败不影响主流程
                }
                out.println(Tui.footer(ansi, provider.info().model(), result.tokenStatus(), shortSession(session)));
                // plan 模式轮末审批(ADR-003 round 25 / notes/25 D4):计划呈现在文本里,
                // end_turn 后问批准;批准 → 退出 plan 继续执行,否则留在 plan
                if (planFeatures && gate.isPlanMode() && "end_turn".equals(result.stopReason())) {
                    out.println();
                    out.print("[plan] 批准该计划并开始执行? (y=批准 / n=继续规划 / 其它=继续聊) ");
                    out.flush();
                    String reply = reader.readLine();
                    if (reply != null && (reply.strip().equalsIgnoreCase("y") || reply.strip().equalsIgnoreCase("yes"))) {
                        gate.setPlanMode(false);
                        out.println("[plan 模式关:计划已批准,可执行写操作。请描述要执行的部分或确认开始]");
                    } else {
                        out.println("[仍在 plan 模式:只读探索,可继续调整计划]");
                    }
                }
            }
        } finally {
            closeMcp(mcpClients);
        }
        return 0;
    }

    /**
     * /init 初始化脚手架(FR-09 / round 35 / notes/36;布局口径 notes/379 起调整):
     * 创建项目配置根 {@code .jclaudecode/} 骨架——settings.json + skills/ commands/ agents/
     * 三个空目录(用户往里放东西时不必先猜目录名),外加 {@code .mcp.json};
     * 已存在的文件/目录一律跳过(不覆盖)。
     *
     * <p>与旧版的差别:此前只建 {@code .jcc/settings.json},而技能/命令/角色却读
     * {@code .jclaudecode/}——首次初始化后用户按提示放文件会放错地方。现在建的全是
     * 真正会被读取的位置;若检测到旧 {@code .jcc/settings.json} 会提示一次(不搬数据)。
     */
    public static void handleInitCommand(Path cwd, PrintStream out) {
        Path assetDir = dev.jclaudecode.JccPaths.projectAssetDir(cwd);
        Path settingsPath = dev.jclaudecode.JccPaths.projectSettingsFile(cwd);
        Path mcpPath = cwd.resolve(".mcp.json");
        // 旧布局判定必须在创建新 settings.json **之前**取——否则本方法自己刚写出的新文件
        // 会把"只存在于旧位置"这个事实掩盖掉(第一版实现就踩了这个顺序坑,被测试抓到)
        boolean legacyLayout = dev.jclaudecode.JccPaths.usesLegacyProjectLayout(cwd);

        // .jclaudecode/ 目录骨架
        try {
            Files.createDirectories(assetDir);
            for (String sub : new String[]{"skills", "commands", "agents"}) {
                Files.createDirectories(assetDir.resolve(sub));
            }
            out.println("[/init] 已就绪 " + assetDir + "/ (skills/ commands/ agents/)");
        } catch (IOException e) {
            out.println("[/init 失败] 创建 .jclaudecode 目录: " + e.getMessage());
        }

        // .jclaudecode/settings.json
        // 审查批次 1 严重 1:旧布局项目**不能**在这里建新文件。模板里带 "deny": [],
        // 一旦建出来,projectSettingsForRead 就会优先命中它,旧 .jcc/settings.json 里的
        // deny/hooks/systemAppend 全部静默失效 —— 而 /init 恰恰是官方推荐的初始化命令,
        // 用户为了"装好环境"反而丢掉安全规则,这是最坏的触发路径。
        // 处置:旧布局下一律不建,只提示合并(与下方旧布局提示同一口径,不自动搬数据)。
        try {
            if (Files.exists(settingsPath)) {
                out.println("[/init] " + settingsPath + " 已存在,跳过");
            } else if (legacyLayout) {
                out.println("[/init] 检测到旧设置 " + dev.jclaudecode.JccPaths.legacyProjectSettingsFile(cwd)
                        + ",仍在生效;为避免空模板遮蔽它(deny/hooks 会失效),本次不创建 "
                        + settingsPath);
            } else {
                String settingsTemplate = "{\n"
                        + "  \"deny\": [],\n"
                        + "  \"allow\": [],\n"
                        + "  \"systemAppend\": null,\n"
                        + "  \"_example\": {\n"
                        + "    \"deny\": [\"Bash(rm -rf *)\", \"Bash(/^git push .*/ )\"],\n"
                        + "    \"allow\": [\"Bash(git commit*)\", \"Bash(npm test*)\"],\n"
                        + "    \"systemAppend\": \"你可以用中文回复,除非用户指定英文。\",\n"
                        + "    \"hooks\": {\"PreToolUse\": [{\"matcher\": \"Read\", \"command\": \"echo 拦截理由 1>&2; exit 2\"}]}\n"
                        + "  },\n"
                        + "  \"_mcpAuth\": \"MCP OAuth 认证见 .mcp.json 的 headers Authorization(或 401 自动授权流,notes/174)\"\n"
                        + "}\n";
                Files.writeString(settingsPath, settingsTemplate, StandardCharsets.UTF_8);
                out.println("[/init] 已创建 " + settingsPath);
            }
        } catch (IOException e) {
            out.println("[/init 失败] 创建 settings.json: " + e.getMessage());
        }

        // 旧布局提示(不自动迁移:搬配置属于用户决定,notes/379 取舍原则 2)
        if (legacyLayout) {
            out.println("[/init] 检测到旧设置 " + dev.jclaudecode.JccPaths.legacyProjectSettingsFile(cwd)
                    + ",仍会被读取;建议把内容合并到 " + settingsPath + " 后删除旧文件");
        }

        // .mcp.json
        try {
            if (Files.exists(mcpPath)) {
                out.println("[/init] " + mcpPath + " 已存在,跳过");
            } else {
                String mcpTemplate = "{\n  \"mcpServers\": {}\n}\n";
                Files.writeString(mcpPath, mcpTemplate, StandardCharsets.UTF_8);
                out.println("[/init] 已创建 " + mcpPath);
            }
        } catch (IOException e) {
            out.println("[/init 失败] 创建 .mcp.json: " + e.getMessage());
        }
    }

    private static int interactive(
            ChatProvider provider, ToolRegistry tools, PermissionGate gate,
            Session session, Path cwd, boolean bypass, boolean planAtStartup, String systemPrompt,
            dev.jclaudecode.tool.Hooks sessionHooks) {

        // plan 模式(ADR-003 round 25 / notes/25):启动旗标 --plan → 交互初始即 plan
        if (planAtStartup && !bypass) {
            gate.setPlanMode(true);
        }

        // v0.4 SP2a:真机 tty + ANSI 且未禁用 → 全屏 TUI;失败回退区块模式(ADR-008 §5)。
        // plan 模式暂强制区块模式(全屏审批 UI 未实现,notes/25 D5 范围)
        if (!gate.isPlanMode() && dev.jclaudecode.tui.Fullscreen.supported()) {
            try {
                return dev.jclaudecode.tui.Fullscreen.runAll(provider, tools, gate, session, cwd,
                        bypass, sessionHooks);
            } catch (Exception e) {
                System.err.println("[全屏 TUI 不可用,回退区块模式] " + e.getMessage());
            }
        }

        PrintStream out = System.out;
        boolean ansi = Tui.enabled(); // JCC_ANSI=0 / NO_COLOR 降级纯文本(notes/16 D4)
        BufferedReader reader = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        Approver approver = approverFor(bypass, reader);

        // plan 模式(ADR-003 round 25 / notes/25):启动旗标 --plan → 交互初始即 plan
        if (planAtStartup && !bypass) {
            gate.setPlanMode(true);
        }

        ToolObserver observer = new ToolObserver() {
            @Override
            public void onToolStart(String toolName, JsonNode input) {
                out.println();
                out.println(Tui.toolLine(ansi, "⚙ " + toolName + " " + Tui.stripAnsi(summarize(input))));
            }

            @Override
            public void onToolEnd(String toolName, String toolUseId, boolean success, String resultPreview) {
                out.println(Tui.toolLine(ansi, "✔ " + toolName + (success ? " 完成" : " 失败") + " — " + Tui.stripAnsi(resultPreview)));
            }

            @Override
            public void onCompaction(String summaryPreview, int preservedMessages) {
                out.println();
                out.println(Tui.toolLine(ansi, "♻ 上下文压缩: 保留最近 " + preservedMessages + " 条消息,摘要: " + Tui.stripAnsi(summaryPreview)));
            }
        };

        try {
            return runRepl(provider, tools, gate, approver, session, cwd, observer, systemPrompt,
                    reader, out, ansi, true, sessionHooks);
        } catch (InterruptedException e) {
            // R544(P1-2 附带)：文案与行为对齐 —— 下面就是 return 0，并不会“回到输入态”。
            // 真要循环内可恢复需把 catch 下推进 runRepl（需单独一轮），至少先把话说对。
            out.println("\n[已中断，交互结束]");
        } catch (IOException e) {
            out.println("\n[出错] " + e.getMessage());
            return 1;
        }
        return 0;
    }

    /** resume 的执行模式(审查 §2.2,round 507):带 {@code -p} 走无头,否则进交互 REPL。 */
    enum ResumeMode {
        HEADLESS,
        INTERACTIVE
    }

    /**
     * {@code --resume} 的路径选择:同时给了 {@code -p/--print} 就必须走<b>无头恢复</b>。
     *
     * <p>此前 resume 分派早于 headless 分支,{@code -p} 被静默丢弃、落进交互 REPL;无 stdin 时
     * {@code readLine} 返回 null → 退出码 0、零 JSON 输出,CI 误判成功。而 {@code --continue + -p}
     * 的报错文案恰恰在教用户用 {@code --resume <id> -p <任务>}。抽成纯函数以便直接断言路由决策。
     *
     * @param resumeSession {@code --resume} 的会话 id/路径;{@code null} 表示未指定
     * @param printPrompt   {@code -p/--print} 的任务文本;{@code null} 表示未指定
     * @return 未指定 {@code --resume} 时返回 {@code null};否则 HEADLESS / INTERACTIVE
     */
    static ResumeMode resumeMode(String resumeSession, String printPrompt) {
        if (resumeSession == null) {
            return null;
        }
        return printPrompt != null ? ResumeMode.HEADLESS : ResumeMode.INTERACTIVE;
    }

    /**
     * 解析 {@code --resume} 的转写路径(第 22 批)。
     *
     * <p>此前直接 {@code Path.of(sessionIdArg)}:相对路径(如 {@code --resume a/s.jsonl}
     * 或 {@code --resume s.jsonl})得到相对 Path,随后 {@code cwd(absolute).relativize(relative)}
     * 抛 {@code IllegalArgumentException: 'other' is a different type of Path} → 用户按
     * USAGE 写相对路径一定恢复失败。现在相对路径按 cwd 解析并规范化成绝对路径;非法路径字符
     * (Windows {@code * ? "} / NUL 等)转成可读 IOException,不再把原始异常文案甩给用户。
     *
     * <p>不含分隔符且不以 {@code .jsonl} 结尾的参数仍按会话 id 前缀在本项目会话里匹配。
     *
     * @param sessionIdArg {@code --resume} 参数(id 前缀或文件路径)
     * @param cwd          当前工作目录(用于解析相对路径与按 id 查会话)
     * @return 规范化后的绝对转写文件路径
     * @throws IOException 非法路径或按 id 未找到匹配会话
     */
    static Path resolveSessionTranscript(String sessionIdArg, Path cwd) throws IOException {
        if (sessionIdArg.contains("/") || sessionIdArg.contains("\\") || sessionIdArg.endsWith(".jsonl")) {
            try {
                Path given = Path.of(sessionIdArg);
                Path base = cwd.toAbsolutePath().normalize();
                return (given.isAbsolute() ? given : base.resolve(given)).toAbsolutePath().normalize();
            } catch (java.nio.file.InvalidPathException e) {
                throw new IOException("无效的会话路径: " + sessionIdArg + " (" + e.getReason() + ")", e);
            }
        }
        List<Path> sessions = Session.listSessions(cwd);
        return sessions.stream()
                .filter(p -> p.getFileName().toString().startsWith(sessionIdArg))
                .findFirst()
                .map(p -> p.toAbsolutePath().normalize())
                .orElseThrow(() -> new IOException("未找到匹配的会话: " + sessionIdArg));
    }

    /**
     * 恢复会话时 stderr 展示用的路径:尽量相对 cwd,跨盘符/不同根时退回绝对路径(第 22 批)。
     *
     * <p>原先直接 {@code cwd.relativize(transcriptFile)}:Windows 下从 C: 恢复 D: 的
     * 会话文件会抛 {@code IllegalArgumentException: 'other' has different root} → 整个恢复
     * 失败;展示用路径不该阻断恢复。
     *
     * @param cwd            当前工作目录
     * @param transcriptFile 已解析的转写文件绝对路径
     * @return 相对 cwd 的路径;无法相对化(跨盘符)时返回规范化的绝对路径
     */
    static String displaySessionPath(Path cwd, Path transcriptFile) {
        Path base = cwd.toAbsolutePath().normalize();
        Path file = transcriptFile.toAbsolutePath().normalize();
        try {
            return base.relativize(file).toString();
        } catch (IllegalArgumentException e) {
            return file.toString();
        }
    }

    /** resume 公共前置的产物:恢复好的会话 + 解析好的 provider。 */
    private record ResumedSession(Session session, ChatProvider provider) {
    }

    /**
     * resume 的公共前置:定位转写文件 → 恢复会话 → 解析模型/provider(交互与无头两条链路共用,
     * 避免"两处各写一遍"漂移 —— 审查 §2.2,round 507)。
     */
    private static ResumedSession openResumedSession(String sessionIdArg, Path cwd, String modelOverride)
            throws IOException {
        Path transcriptFile = resolveSessionTranscript(sessionIdArg, cwd);
        // 路径可读(notes/75 D1):优先转相对路径;跨盘符退回绝对路径,不让展示逻辑阻断恢复
        String displayPath = displaySessionPath(cwd, transcriptFile);
        Session session = Session.resume(transcriptFile);
        int msgs = session.messages().size();
        int compacts = session.compactions().size();
        // 合并输出(notes/83 D1 + notes/90 D1):一行显示完整会话概况含天数
        long ageDays = sessionAgeDays(transcriptFile);
        System.err.println("[恢复] " + displayPath + ": " + msgs + " 条消息"
                + (compacts > 0 ? "(" + compacts + " 次压缩)" : "")
                + " 会话龄: " + ageDays + " 天");
        // 旧会话提示(notes/62 D1/D2 + notes/111 D1):阈值 JCC_SESSION_OLD_DAYS(默认30),<=0 禁用
        long oldDays = parseLongOr(System.getenv("JCC_SESSION_OLD_DAYS"), 30);
        if (oldDays > 0 && ageDays > oldDays) {
            System.err.println("[提示] 该会话较旧(超过 " + ageDays + " 天),建议 /compact 或新建会话");
        }
        // 目录一致性提示(notes/94 D2 + notes/139 D1):meta 记录的创建目录与当前目录不同时警告
        String cwdWarning = cwdMismatchWarning(session, Path.of(""));
        if (cwdWarning != null) {
            System.err.println(cwdWarning);
        }

        // 默认模型:--model 旗标优先,否则沿用会话 meta 记录的模型(notes/14 D3)
        String model = modelOverride;
        if (model == null || model.isBlank()) {
            String fromMeta = metaModelOf(session);
            if (fromMeta != null) {
                System.err.println("恢复会话模型: " + fromMeta);
                model = fromMeta;
            }
        }
        ChatProvider provider = providerForRun(model);
        System.err.println("对话模型: " + provider.info().displayName());
        return new ResumedSession(session, provider);
    }

    private static int resumeSession(String sessionIdArg, Path cwd, ToolRegistry tools, PermissionGate gate,
            boolean bypass, String modelOverride, String systemPrompt,
            dev.jclaudecode.tool.Hooks sessionHooks) {
        try {
            ResumedSession resumed = openResumedSession(sessionIdArg, cwd, modelOverride);
            Session session = resumed.session();
            ChatProvider provider = resumed.provider();

            // 子代理工具(notes/323):resume 路径同样注册(tools 与 runRepl 共用同一 registry)
            // 批次 7 §2.13:复用会话级 Hooks
            registerTaskTool(tools, gate, cwd, provider, sessionHooks);

            boolean ansi = Tui.enabled(); // JCC_ANSI=0 / NO_COLOR 降级纯文本(notes/16 D4)
            PrintStream out0 = System.out;
            ToolObserver observer = new ToolObserver() {
                @Override
                public void onToolStart(String toolName, com.fasterxml.jackson.databind.JsonNode input) {
                    out0.println();
                    out0.println(Tui.toolLine(ansi, "⚙ " + toolName + " " + Tui.stripAnsi(summarize(input))));
                }
                @Override
                public void onToolEnd(String toolName, String toolUseId, boolean success, String resultPreview) {
                    out0.println(Tui.toolLine(ansi, "✔ " + toolName + (success ? " 完成" : " 失败") + " — " + Tui.stripAnsi(resultPreview)));
                }
                @Override
                public void onCompaction(String summaryPreview, int preservedMessages) {
                    out0.println();
                    out0.println(Tui.toolLine(ansi, "♻ 上下文压缩: 保留最近 " + preservedMessages + " 条消息,摘要: " + Tui.stripAnsi(summaryPreview)));
                }
            };
            BufferedReader reader = new BufferedReader(new InputStreamReader(System.in, java.nio.charset.StandardCharsets.UTF_8));
            Approver approver = approverFor(bypass, reader);
            PrintStream out = System.out;
            try {
                // resume 路径无 plan 切换/审批(planFeatures=false,notes/33 D4)
                return runRepl(provider, tools, gate, approver, session, cwd, observer, systemPrompt,
                        reader, out, ansi, false, sessionHooks);
            } catch (InterruptedException e) {
                System.out.println("\n[已中断]");
                return 130;
            } catch (IOException e) {
                System.err.println("恢复失败: " + e.getMessage());
                return 1;
            }
        } catch (Exception e) {
            System.err.println("恢复失败: " + e.getMessage());
            return 1;
        }
    }

    /**
     * 无头恢复会话并执行一次任务(审查 §2.2,round 507):{@code --resume <id> -p <任务>}。
     *
     * <p>与交互恢复共用 {@link #openResumedSession} 的前置,只把 REPL 换成 {@link #headless}:
     * 这样 CI 的 {@code jcc --resume <id> -p "任务"} 才真的无头执行、输出 JSON 并以真实退出码
     * 结束,而不是静默进交互循环、退出码 0。
     */
    private static int resumeHeadless(String sessionIdArg, String printPrompt, Path cwd, ToolRegistry tools,
            PermissionGate gate, boolean bypass, String modelOverride, String systemPrompt,
            String outputFormat, String jsonSchemaText, dev.jclaudecode.tool.Hooks sessionHooks) {
        try {
            ResumedSession resumed = openResumedSession(sessionIdArg, cwd, modelOverride);
            Session session = resumed.session();
            ChatProvider provider = resumed.provider();
            registerTaskTool(tools, gate, cwd, provider, sessionHooks);
            HeadlessOutput out = new HeadlessOutput(
                    outputFormat == null ? FORMAT_JSON : outputFormat, System.out,
                    session.sessionId(), provider.info().displayName(), toolNames(tools),
                    dev.jclaudecode.llm.UsageTracker.shared());
            return headless(newLoop(provider, tools, gate, approverFor(bypass, null),
                    session, cwd, out, systemPrompt, sessionHooks), printPrompt, out, jsonSchemaText);
        } catch (Exception e) {
            System.err.println("恢复失败: " + e.getMessage());
            return 1;
        }
    }

    /** 会话短标签(前 8 位,状态行用)。 */
    static String shortSession(Session session) {
        String id = session.sessionId();
        return id.length() <= 8 ? id : id.substring(0, 8);
    }

    /**
     * 环境自检条目(notes/381,阶段十一 G68):{@code /doctor} 的**静态**部分(不出网)。
     * 纯组装、不打印——REPL 渲染多行、TUI 压成单行,两端消费的是同一份事实。
     *
     * @param cwd          项目目录
     * @param provider     当前 provider(取 info 与生效模型名)
     * @param mcpConnected 已连接的 MCP server 数
     */
    public static java.util.List<Doctor.Item> doctorItems(Path cwd, ChatProvider provider, int mcpConnected) {
        java.util.List<Doctor.Item> items = new java.util.ArrayList<>();
        var info = provider.info();
        boolean anthropic = isAnthropicProvider();
        String providerModel = System.getenv(anthropic ? "ANTHROPIC_MODEL" : "OPENAI_MODEL");
        items.add(Doctor.providerCheck(info, dev.jclaudecode.llm.Providers.sourceOf(
                info.model(), System.getenv("JCC_MODEL"), providerModel)));
        String keyName = Doctor.requiredKeyName(info.id());
        items.add(Doctor.keyCheck(info.id(), keyName == null ? null : System.getenv(keyName)));
        java.util.Map<String, String> env = System.getenv();
        String home = env.get("JCC_HOME");
        items.add(Doctor.layoutCheck(cwd, env, home != null && !home.isBlank()));
        items.add(Doctor.settingsCheck(cwd));
        items.add(Doctor.hooksCheck(cwd, env));
        items.add(Doctor.extensionCheck(cwd));
        items.add(Doctor.mcpCheck(cwd, mcpConnected));
        items.add(Doctor.sessionsCheck(cwd));
        items.add(Doctor.proxyCheck(env));
        return items;
    }

    /**
     * 已连接的 MCP server 数(notes/381,{@code /doctor} 用):按适配器类型判认、
     * 以 server 原始名去重计数。
     *
     * <p>审查修复:此前按 "{@code mcp__}" 前缀匹配工具名,而 MCP 工具的实际命名是
     * {@code <server>_<tool>}(无 mcp__ 前缀,{@code McpResourceTool} 注释已明确),
     * 导致计数恒为 0。改为遍历注册表里的工具实例、按适配器类型取出 server 名——
     * 类型判断对任意 server/tool 命名都无歧义。两端走同一实现,才不会对
     * "MCP 到底连了几个"给出两个答案——这正是 notes/380 的拉平纪律。
     */
    public static int connectedMcpServers(ToolRegistry tools) {
        java.util.Set<String> servers = new java.util.HashSet<>();
        for (dev.jclaudecode.tool.Tool tool : tools.all()) {
            String server = McpTool.serverNameOf(tool);
            if (server != null) {
                servers.add(server);
            }
        }
        return servers.size();
    }

    /** 当前 provider 的端点(notes/381 /doctor 连通性用;与 Provider 内部读法同源)。 */
    public static String baseUrlForProvider() {
        return isAnthropicProvider() ? System.getenv("ANTHROPIC_BASE_URL") : System.getenv("OPENAI_BASE_URL");
    }

    /** 当前 provider 的密钥。 */
    public static String apiKeyForProvider() {
        return isAnthropicProvider() ? System.getenv("ANTHROPIC_API_KEY") : System.getenv("OPENAI_API_KEY");
    }

    /** 把自检结果压成单行(TUI 的 notice 只容一行:计数 + 非正常项摘要)。 */
    public static String doctorNotice(java.util.List<Doctor.Item> items) {
        int bad = Doctor.count(items, Doctor.Status.FAIL);
        int warn = Doctor.count(items, Doctor.Status.WARN);
        StringBuilder sb = new StringBuilder("自检: ")
                .append(bad == 0 && warn == 0 ? "全部正常" : bad + " 异常 / " + warn + " 需注意");
        for (Doctor.Item item : items) {
            if (item.status() != Doctor.Status.OK) {
                sb.append(" · ").append(item.name()).append(' ')
                        .append(item.status().mark()).append(' ').append(clip(item.detail(), 40));
            }
        }
        if (bad == 0 && warn == 0) {
            sb.append(" — 详情: REPL /doctor");
        }
        return sb.toString();
    }

    /**
     * 双端命令面拉平(notes/380,阶段十一 G67):以下纯函数是 REPL 与 TUI 的<b>唯一</b>实现,
     * 两个前端各自只负责"把结果塞进多行输出 / 塞进单行 notice"——与 {@link #applyMode}
     * 同款"单一来源"纪律,避免同一命令在两个前端长出两套行为。
     */

    /**
     * R514:/mcp —— MCP 连接面板(server 状态/清单规模/最近调用延迟/最近错误),
     * 双端共用纯函数。REPL 传 {@code mcpClients}(有连接句柄,信息全);
     * TUI 不持有连接句柄,传 {@code null} —— 面板降级为"注册表归组 + 提示"
     * (命令面一致,详情见 REPL,与 /audit 的双端口径相同)。
     *
     * @param tools   当前注册表(按 server 归组工具)
     * @param clients 已连接的 MCP 客户端;null = 无句柄(降级展示)
     * @return 多行面板文本
     */
    public static String handleMcpPanel(dev.jclaudecode.tool.ToolRegistry tools,
            java.util.List<McpClient> clients) {
        // 按 server 归组注册表里的 MCP 工具(用适配器的归属字段,不做前缀字符串猜测)
        java.util.Map<String, List<String>> toolsByServer = new java.util.LinkedHashMap<>();
        for (dev.jclaudecode.tool.Tool tool : tools.all()) {
            String server = McpTool.serverNameOf(tool);
            if (server != null) {
                toolsByServer.computeIfAbsent(server, k -> new ArrayList<>())
                        .add(tool.spec().name());
            }
        }
        if (toolsByServer.isEmpty()) {
            return "[/mcp] 未连接任何 MCP server(全局层看 ~/.jcc/.mcp.json;"
                    + "项目层 .mcp.json 需 /trust-mcp 两步授权)。";
        }
        StringBuilder sb = new StringBuilder("[/mcp] 已连接 ").append(toolsByServer.size())
                .append(" 个 server:\n");
        java.util.Set<String> described = new java.util.HashSet<>();
        if (clients != null) {
            for (McpClient client : clients) {
                described.add(client.serverName());
                sb.append("  ").append(client.describe()).append('\n');
                List<String> names = toolsByServer.get(client.serverName());
                if (names != null) {
                    sb.append("    注册工具: ").append(String.join(", ", names)).append('\n');
                }
            }
        } else {
            sb.append("  (TUI 通道不持有连接句柄,连接状态/延迟/最近错误仅 REPL 的 /mcp 可见)\n");
        }
        for (var e : toolsByServer.entrySet()) {
            if (!described.contains(e.getKey())) {
                sb.append("  [").append(e.getKey()).append("] (连接句柄不在当前列表)注册工具: ")
                        .append(String.join(", ", e.getValue())).append('\n');
            }
        }
        return sb.toString().stripTrailing();
    }

    /**
     * R506:/audit —— 查看权限审计日志(R502 轮转后的 {@code audit.jsonl})最近条目,
     * 双端共用纯函数(REPL 直打;TUI 的 notice 单行通道只留首行)。
     *
     * <p>arg 形态:空 = 最近 20 条;纯数字 N = 最近 N 条(夹到 1~200);
     * {@code ALLOWED/ASK/DENIED}(大小写不敏感)= 按 verdict 过滤;可组合
     * (如 {@code /audit 50 DENIED})。读取走<b>尾部限量</b>(512KB)而非整文件加载 ——
     * 与 R500 对 BackgroundTasks 的口径一致,超大审计文件不会撑爆堆;
     * 尾部首行可能被截断,该行仅影响展示不影响判定。
     *
     * @param arg 命令参数(可空)
     * @return 多行结果文本
     */
    public static String handleAudit(String arg) {
        return handleAudit(arg, dev.jclaudecode.JccPaths.globalAssetDir().resolve("audit.jsonl"));
    }

    /** 测试接缝:显式指定审计文件。 */
    static String handleAudit(String arg, java.nio.file.Path auditFile) {
        if (!java.nio.file.Files.isRegularFile(auditFile)) {
            return "[/audit] 暂无审计日志(权限裁决未发生,或已用 JCC_AUDIT=0 关闭)。";
        }
        int limit = 20;
        String verdictFilter = null;
        if (arg != null && !arg.isBlank()) {
            for (String token : arg.strip().split("\\s+")) {
                if (token.matches("\\d+")) {
                    // R507(审查 §2.4):token 全是数字也可能超出 int(如 9999999999),
                    // 裸 Integer.parseInt 会抛 NumberFormatException 穿透 REPL/TUI 打死会话;
                    // parseIntOr 兜底(与 /rewind、/restore、/tasks kill 的既有口径一致)。
                    limit = Math.min(Math.max(parseIntOr(token, 20), 1), 200);
                } else {
                    String v = token.toUpperCase(java.util.Locale.ROOT);
                    if (v.equals("ALLOWED") || v.equals("ASK") || v.equals("DENIED")) {
                        verdictFilter = v;
                    } else {
                        return "[/audit] 无法识别的参数: " + token
                                + "(用法:/audit [条数] [ALLOWED|ASK|DENIED])";
                    }
                }
            }
        }
        List<String> lines;
        try {
            lines = tailLines(auditFile, 512 * 1024);
        } catch (IOException e) {
            return "[/audit] 读取审计日志失败: " + e.getMessage();
        }
        List<String> picked = new ArrayList<>();
        for (int i = lines.size() - 1; i >= 0 && picked.size() < limit; i--) {
            String line = lines.get(i);
            if (verdictFilter != null && !line.contains("\"verdict\":\"" + verdictFilter + "\"")) {
                continue;
            }
            picked.add(line);
        }
        if (picked.isEmpty()) {
            return "[/audit] " + auditFile.getFileName() + " 共约 " + lines.size()
                    + " 条(尾部 512KB),最近无匹配" + (verdictFilter == null ? "" : "(" + verdictFilter + ")")
                    + "条目。";
        }
        StringBuilder sb = new StringBuilder("[/audit] 最近 ").append(picked.size()).append(" 条");
        if (verdictFilter != null) {
            sb.append("(verdict=").append(verdictFilter).append(')');
        }
        sb.append("(新→旧):\n");
        for (String line : picked) {
            sb.append(line).append('\n');
        }
        return sb.toString().stripTrailing();
    }

    /**
     * R506:从文件尾部限量读取(最多 tailBytes 字节)。尾部首行若被截断则原样保留
     * (展示用,verdict 过滤对截断行可能失配 —— 可接受);按 UTF-8 解码。
     */
    private static List<String> tailLines(java.nio.file.Path file, int tailBytes) throws IOException {
        long size = java.nio.file.Files.size(file);
        long start = Math.max(0, size - tailBytes);
        byte[] data = new byte[(int) (size - start)];
        try (var raf = new java.io.RandomAccessFile(file.toFile(), "r")) {
            raf.seek(start);
            raf.readFully(data);
        }
        List<String> lines = new ArrayList<>();
        for (String line : new String(data, StandardCharsets.UTF_8).split("\n", -1)) {
            if (!line.isBlank()) {
                lines.add(line.strip());
            }
        }
        return lines;
    }

    /** /usage 的单行摘要(TUI 的 notice 是单行通道;多行全文仍走 {@code UsageTracker#summary})。 */
    public static String usageNotice(dev.jclaudecode.llm.UsageTracker tracker) {
        StringBuilder sb = new StringBuilder()
                .append("用量: 输入 ").append(tracker.totalInput())
                .append(" / 输出 ").append(tracker.totalOutput())
                .append(" token(共 ").append(tracker.turns()).append(" 轮)");
        if (tracker.cacheRead() > 0 || tracker.cacheCreation() > 0) {
            sb.append(" · 缓存命中 ").append(tracker.cacheRead())
                    .append(" / 写入 ").append(tracker.cacheCreation());
        }
        double cost = tracker.costUsd();
        sb.append(cost >= 0
                ? String.format(java.util.Locale.ROOT, " · 约 $%.4f", cost)
                : " · 未配单价(JCC_PRICE_*_PER_MTOK)");
        return sb.toString();
    }

    /**
     * 解析整数环境变量,非法/缺失时用默认值(审查 §2.23,round 490)。
     *
     * <p>为什么不直接 {@code Long.parseLong}:它抛 {@code NumberFormatException}
     * (未检查),会一路穿透 REPL/TUI 主循环把进程打挂 —— 一个拼错的环境变量
     * 就让整个工具起不来,而报错信息还跟"环境变量"毫无关系,极难定位。
     * 与 {@code Hooks.readTimeout}、{@code Checkpoints.effectiveKeep} 的既有口径一致:
     * 配置非法就回落默认,不阻塞启动。
     *
     * @param raw      原始取值;null/空白均视为"未设置"
     * @param fallback 缺失或非法时的默认值
     * @return 解析结果或 {@code fallback}
     */
    public static long parseLongOr(String raw, long fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Long.parseLong(raw.strip());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /**
     * 同 {@link #parseLongOr},整数版。
     *
     * @param raw      原始取值
     * @param fallback 缺失或非法时的默认值
     * @return 解析结果或 {@code fallback}
     */
    public static int parseIntOr(String raw, int fallback) {
        return (int) Math.max(Integer.MIN_VALUE,
                Math.min(Integer.MAX_VALUE, parseLongOr(raw, fallback)));
    }

    /**
     * R488:/trust-hooks;R489:/trust-mcp —— 查看并信任项目层 hooks / MCP(两步制,审查 P1 修复)。
     *
     * <p><b>为什么需要它</b>:项目层 {@code .jclaudecode/settings.json} 的 hooks 与
     * {@code .mcp.json} 的 mcpServers 都随仓库分发,且都是"启动即执行的本机代码"
     * (shell 命令 / stdio 子进程)。默认拒绝执行未信任的项目层配置,本命令负责
     * "让用户看清楚要授权什么,再授权"。
     *
     * <p><b>两步制(informed consent 的真正落地)</b>:此前实现是"先写台账、原文拼在返回
     * 文案里事后展示"——展示时授权已经完成,一次误触/被注入的 /trust-hooks 即完成授权。
     * 现在 {@code /trust-hooks} 只预览(打印配置段原文与指纹,<b>不写台账</b>),
     * {@code /trust-hooks confirm} 才真正落账。两类共用 {@link #handleTrust} 是因为
     * 授权流程的每一步(定位文件、算指纹、查台账、展示原文、写台账)完全相同。
     *
     * @param cwd 工作目录
     * @return 多行结果文本
     */
    public static String handleTrustHooks(Path cwd) {
        return handleTrustHooks(cwd, dev.jclaudecode.tool.ProjectTrust.trustFile(), false);
    }

    /** /trust-hooks confirm:预览确认后的真正落账入口。 */
    public static String handleTrustHooksConfirm(Path cwd) {
        return handleTrustHooks(cwd, dev.jclaudecode.tool.ProjectTrust.trustFile(), true);
    }

    /** 测试接缝:显式指定信任台账(一步直接授权,不碰真实 ~/.jclaudecode)。 */
    static String handleTrustHooks(Path cwd, Path trustFile) {
        return handleTrustHooks(cwd, trustFile, true);
    }

    static String handleTrustHooks(Path cwd, Path trustFile, boolean confirmed) {
        return handleTrust(dev.jclaudecode.tool.ProjectTrust.Kind.HOOKS, cwd, trustFile, confirmed);
    }

    /** R489:/trust-mcp —— 查看并信任项目层 MCP 服务器(两步制,语义同 {@link #handleTrustHooks})。 */
    public static String handleTrustMcp(Path cwd) {
        return handleTrustMcp(cwd, dev.jclaudecode.tool.ProjectTrust.trustFile(), false);
    }

    /** /trust-mcp confirm:预览确认后的真正落账入口。 */
    public static String handleTrustMcpConfirm(Path cwd) {
        return handleTrustMcp(cwd, dev.jclaudecode.tool.ProjectTrust.trustFile(), true);
    }

    /** 测试接缝:显式指定信任台账(一步直接授权,不碰真实 ~/.jclaudecode)。 */
    static String handleTrustMcp(Path cwd, Path trustFile) {
        return handleTrustMcp(cwd, trustFile, true);
    }

    static String handleTrustMcp(Path cwd, Path trustFile, boolean confirmed) {
        return handleTrust(dev.jclaudecode.tool.ProjectTrust.Kind.MCP, cwd, trustFile, confirmed);
    }

    /**
     * 授权流程的共用实现。
     *
     * @param confirmed false = 只预览(展示配置段原文与指纹,<b>不写台账</b>,
     *                  指路 {@code <cmd> confirm});true = 展示原文并写台账
     */
    private static String handleTrust(dev.jclaudecode.tool.ProjectTrust.Kind kind, Path cwd,
            Path trustFile, boolean confirmed) {
        String cmd = kind == dev.jclaudecode.tool.ProjectTrust.Kind.MCP ? "/trust-mcp" : "/trust-hooks";
        String envVar = kind == dev.jclaudecode.tool.ProjectTrust.Kind.MCP
                ? "JCC_TRUST_PROJECT_MCP" : "JCC_TRUST_PROJECT_HOOKS";
        String subtree = kind.subtreeKey();
        Path projectFile = dev.jclaudecode.tool.ProjectTrust.configFileOf(kind, cwd);
        String fingerprint = dev.jclaudecode.tool.ProjectTrust.fingerprintOf(kind, projectFile);
        if (fingerprint.isBlank()) {
            return "[" + cmd + "] 项目层没有 " + kind.label() + " 配置,无需授权(检查过的文件: "
                    + projectFile + ")";
        }
        String fp8 = fingerprint.substring(0, Math.min(8, fingerprint.length()));
        if (dev.jclaudecode.tool.ProjectTrust.isTrusted(kind, trustFile, projectFile, fingerprint)) {
            return "[" + cmd + "] 项目层 " + kind.label() + " 已信任(指纹 " + fp8 + "),无需重复授权。";
        }
        String content;
        try {
            com.fasterxml.jackson.databind.JsonNode root = new com.fasterxml.jackson.databind.ObjectMapper()
                    .readTree(Files.readString(projectFile, StandardCharsets.UTF_8));
            com.fasterxml.jackson.databind.JsonNode section = root == null ? null : root.path(subtree);
            content = section == null || !section.isObject()
                    ? "(无法解析 " + subtree + " 段)" : section.toPrettyString();
        } catch (Exception e) {
            return "[" + cmd + "] 读取 " + projectFile + " 失败: " + e.getMessage();
        }
        if (!confirmed) {
            // 预览:只展示,绝不写台账。授权必须发生在"用户看清楚内容之后"的显式 confirm
            return "[" + cmd + "] 该项目层 " + kind.label() + " 尚未授权。以下是将要授权的 "
                    + projectFile + " 的 " + subtree + " 段原文(指纹 " + fp8 + "),"
                    + "确认可信后执行 " + cmd + " confirm 完成授权:\n" + content
                    + "\n注意:该文件的 " + subtree + " 段一旦改动,指纹变化,"
                    + "需重新执行 " + cmd + " confirm。";
        }
        try {
            dev.jclaudecode.tool.ProjectTrust.trust(kind, trustFile, projectFile, fingerprint);
        } catch (IOException e) {
            return "[" + cmd + "] 写入信任台账失败: " + e.getMessage()
                    + "(可改用环境变量 " + envVar + "=1 临时信任)";
        }
        return "[" + cmd + "] 已信任该项目层 " + kind.label() + "(指纹 " + fp8 + "),**下次启动生效**。\n"
                + "授权内容(" + projectFile + " 的 " + subtree + " 段):\n" + content + "\n"
                + "注意:该文件的 " + subtree + " 段一旦改动,指纹变化,需重新授权。";
    }

    /**
     * R460/461:/sessions 会话管理(双端共用纯函数)。arg 形态:
     * 无参=列表(最多 10);{@code rename <id前缀> <名称>};{@code rm <id前缀>}(软删);
     * {@code find <关键词>}。返回多行文本(REPL 直印;TUI 压缩为单行 notice)。
     */
    public static String handleSessions(Path cwd, String arg) {
        List<Path> sessions;
        try {
            sessions = dev.jclaudecode.session.Session.listSessions(cwd);
        } catch (IOException e) {
            return "[/sessions] 列表失败: " + e.getMessage();
        }
        return handleSessionsFrom(sessions, arg);
    }

    /** 测试接缝:注入会话文件列表(handleSessions 读取真实根;测试注入 @TempDir 文件)。 */
    /**
     * R493:/cleanup —— 会话目录垃圾清理(机制学自 soloncode-ref 的 SessionJanitor)。
     *
     * <p>默认<b>只读</b>:报告"扫了多少、保留多少、新鲜度保护跳过多少、可清理多少",
     * 不碰任何文件;确认后才用 {@code /cleanup apply} 真删。
     * 清理判据与安全边界见 {@link dev.jclaudecode.session.SessionJanitor}。
     *
     * @param arg 空 = 只读报告;{@code apply} = 执行清理
     * @return 一行/多行报告
     */
    public static String handleCleanup(String arg) {
        boolean apply = arg != null && arg.strip().equals("apply");
        var scan = dev.jclaudecode.session.SessionJanitor.scan();
        StringBuilder sb = new StringBuilder();
        sb.append("[/cleanup] 扫描 ").append(scan.scanned()).append(" 个项目目录:保留 ")
                .append(scan.kept()).append("、新鲜度保护 ").append(scan.tooFresh())
                .append("、可清理 ").append(scan.zombieCount());
        if (scan.zombieCount() == 0) {
            sb.append("\n无需清理。");
            return sb.toString();
        }
        if (!apply) {
            sb.append("\n(只读报告,未删任何东西。判据:目录内除 *.tmp 崩溃残留外没有任何条目,")
                    .append("且近 ").append(dev.jclaudecode.session.SessionJanitor.DEFAULT_FRESHNESS.toMinutes())
                    .append(" 分钟未改动;软删会话与会话文件一律保留)")
                    .append("\n确认后执行:/cleanup apply");
            return sb.toString();
        }
        var purge = dev.jclaudecode.session.SessionJanitor.purge(scan.zombies());
        sb.append("\n已删除 ").append(purge.deleted()).append(" 个目录");
        if (!purge.failures().isEmpty()) {
            sb.append(";").append(purge.failures().size()).append(" 个失败(下次再试,余者已跳过)");
            purge.failures().stream().limit(3).forEach(f -> sb.append("\n  ").append(f));
        }
        return sb.toString();
    }

    static String handleSessionsFrom(List<Path> sessions, String arg) {
        String[] parts = arg == null ? new String[0] : arg.strip().split("\\s+", 2);
        StringBuilder sb = new StringBuilder();
        if (parts.length == 0 || parts[0].isEmpty()) {
            if (sessions.isEmpty()) {
                return "[/sessions] 本项目暂无会话";
            }
            sb.append("最近会话(本项目,最多 10,共 ").append(sessions.size()).append("):");
            sessions.stream().limit(10).forEach(p ->
                    sb.append("\n  ").append(dev.jclaudecode.session.Session.summaryLine(p)));
            sb.append("\n子命令: /sessions rename <id前缀> <名称> | /sessions rm <id前缀>(软删) | /sessions find <关键词>");
            return sb.toString();
        }
        switch (parts[0]) {
            case "rename" -> {
                String[] rest = parts.length > 1 ? parts[1].split("\\s+", 2) : new String[0];
                if (rest.length < 2 || rest[0].isBlank() || rest[1].isBlank()) {
                    return "[/sessions] 用法: /sessions rename <id前缀> <名称>";
                }
                try {
                    dev.jclaudecode.session.Session s =
                            dev.jclaudecode.session.Session.findByPrefix(sessions, rest[0]);
                    if (s == null) {
                        return "[/sessions] id 前缀 \"" + rest[0] + "\" 未唯一命中(先 /sessions 看列表)";
                    }
                    s.rename(rest[1].strip());
                    return "[/sessions] 已重命名为 \"" + rest[1].strip() + "\"";
                } catch (IOException e) {
                    return "[/sessions] 重命名失败: " + e.getMessage();
                }
            }
            case "rm" -> {
                if (parts.length < 2 || parts[1].isBlank()) {
                    return "[/sessions] 用法: /sessions rm <id前缀>(软删,可用手工去后缀恢复)";
                }
                try {
                    dev.jclaudecode.session.Session s =
                            dev.jclaudecode.session.Session.findByPrefix(sessions, parts[1]);
                    if (s == null) {
                        return "[/sessions] id 前缀 \"" + parts[1] + "\" 未唯一命中";
                    }
                    Path moved = s.softDelete();
                    return "[/sessions] 已软删(恢复=去 .deleted 后缀): " + moved.getFileName();
                } catch (IOException e) {
                    return "[/sessions] 删除失败: " + e.getMessage();
                }
            }
            case "find" -> {
                if (parts.length < 2 || parts[1].isBlank()) {
                    return "[/sessions] 用法: /sessions find <关键词>";
                }
                String needle = parts[1];
                sb.append("包含 \"").append(needle).append("\" 的会话:");
                int found = 0;
                for (Path p : sessions) {
                    if (found >= 10) {
                        sb.append("\n  …(仅显示前 10)");
                        break;
                    }
                    try {
                        // R544(P2-9)：不再整读 —— 一个长会话的 transcript 可到几十~几百 MB
                        // （工具输出全量落盘），而这里是“对每个会话逐个 readString 再 contains”，
                        // 循环里 OOM 会直接打死 REPL。改流式逐行 + 单文件行数上限
                        // （跟 Session.firstUserSnippet 的“最多读前 60 行”同一范式）。
                        if (transcriptContains(p, needle)) {
                            sb.append("\n  ").append(
                                    dev.jclaudecode.session.Session.summaryLine(p));
                            found++;
                        }
                    } catch (IOException ignored) {
                        // 单文件读失败跳过
                    }
                }
                if (found == 0 && sb.indexOf("\n  ") < 0) {
                    return "[/sessions] 未找到包含 \"" + needle + "\" 的会话";
                }
                return sb.toString();
            }
            default -> {
                return "[/sessions] 未知子命令 \"" + parts[0] + "\"(可用: rename / rm / find,或无参列表)";
            }
        }
    }

    /** {@link #transcriptContains} 的单文件扫描上限（行）。 */
    static final int SESSION_FIND_MAX_LINES = 20_000;

    /**
     * /sessions find 专用：流式扫转写文件找关键词，单文件最多扫 {@code SESSION_FIND_MAX_LINES} 行。
     *
     * <p>超限就停（当“未命中”）：漏一个超长会话的代价远小于把整个项目目录读进堆。
     */
    static boolean transcriptContains(Path transcript, String needle) throws java.io.IOException {
        try (var reader = java.nio.file.Files.newBufferedReader(transcript, StandardCharsets.UTF_8)) {
            String line;
            int scanned = 0;
            while ((line = reader.readLine()) != null) {
                if (++scanned > SESSION_FIND_MAX_LINES) {
                    return false;
                }
                if (line.contains(needle)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** /init 初始化脚手架(FR-09 / round 35 / notes/36): */
    public static String historyNotice(dev.jclaudecode.cli.InputHistory history) {
        var recent = history.recent(dev.jclaudecode.cli.InputHistory.DEFAULT_RECENT);
        if (recent.isEmpty()) {
            return "(暂无历史记录)";
        }
        int from = Math.max(0, recent.size() - 5);
        StringBuilder sb = new StringBuilder("最近 " + recent.size() + " 条(末 5):");
        for (int i = from; i < recent.size(); i++) {
            sb.append(" [").append(i + 1).append("] ").append(clip(recent.get(i), 24));
        }
        return sb.toString();
    }

    /** 单行化并截断(notice/单行通道用)。 */
    private static String clip(String text, int max) {
        String one = text.replace('\n', ' ').replace('\r', ' ').strip();
        return one.length() <= max ? one : dev.jclaudecode.tool.TruncateService.safeCut(one, max) + "…";
    }

    /** /theme 参数校验:合法返回小写主题名,非法/空返回 null。 */
    static String normalizeTheme(String arg) {
        if (arg == null || arg.isBlank()) {
            return null;
        }
        String name = arg.strip().toLowerCase(java.util.Locale.ROOT);
        return name.equals("plain") || name.equals("default") ? name : null;
    }

    /**
     * 把主题写进项目 settings.json(notes/380:从 {@code Fullscreen} 迁出,REPL/TUI 同一实现)。
     * read-modify-write 保留既有字段;fail-soft:任何 IO/JSON 失败返回 false
     * (主题切换本身仍在本进程生效,只是没落盘)。
     */
    public static boolean persistTheme(Path cwd, String name) {
        // 审查批次 1 严重 1:写永远落新位置(notes/379 "双读单写"),但基线取
        // SettingsManager.projectSettingsForWrite —— 新位置不存在时以旧 .jcc/settings.json
        // 内容为基线。否则旧布局项目切一次配色就会建出空壳新文件,遮蔽旧文件,
        // 把用户的 deny/hooks/systemAppend 一起废掉(改配色不该动安全规则)。
        Path settingsFile = dev.jclaudecode.JccPaths.projectSettingsFile(cwd);
        try {
            com.fasterxml.jackson.databind.ObjectMapper mapper =
                    new com.fasterxml.jackson.databind.ObjectMapper();
            com.fasterxml.jackson.databind.node.ObjectNode root =
                    dev.jclaudecode.tool.SettingsManager.projectSettingsForWrite(cwd);
            if (!Files.isRegularFile(settingsFile)) {
                Files.createDirectories(settingsFile.getParent());
            }
            root.put("theme", name);
            // R541(P1-4)：这里写的正是安全设置文件（permissions/hooks 同一份）—— 必须走原子写。
            // 旧的 writeValue(toFile) 直接截断，ENOSPC/断电/进程被杀会留下半截 JSON，
            // 而那层的解析失败降级为"空层"（deny 一起消失，fail-open）。
            dev.jclaudecode.tool.SettingsManager.writeAtomically(settingsFile,
                    mapper.writerWithDefaultPrettyPrinter().writeValueAsString(root) + System.lineSeparator());
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 切换权限模式(notes/338,学自 soloncode-ref 的 plan/acceptEdits/sandbox 档位)。
     *
     * <p><b>为什么模式与 plan 互斥</b>:两者都能表达"更严/更松",同时打开会出现
     * "sandbox 里套着 plan"这类无法解释的状态。故切模式即清 plan,{@code /plan} 切回 default。</p>
     *
     * @param gate 权限网关(就地修改)
     * @param arg  模式名;null/空表示只查询当前模式
     * @return 给用户看的提示文案
     */
    public static String applyMode(PermissionGate gate, String arg) {
        String usage = "可用: default(默认) / acceptEdits(编辑免确认,Bash 仍问) / sandbox(只读+工作区内写)";
        if (arg == null || arg.isBlank()) {
            return "当前权限模式: " + gate.modeName() + "。" + usage;
        }
        switch (arg) {
            case "default" -> {
                gate.setMode(PermissionGate.Mode.DEFAULT);
                gate.setPlanMode(false);
                return "已切到 default 模式:只读自动放行,写/执行按规则或询问。";
            }
            case "acceptEdits" -> {
                gate.setMode(PermissionGate.Mode.ACCEPT_EDITS);
                gate.setPlanMode(false);
                return "已切到 acceptEdits 模式:Edit/Write 不再逐个确认;Bash 仍需确认。";
            }
            case "sandbox" -> {
                gate.setMode(PermissionGate.Mode.SANDBOX);
                gate.setPlanMode(false);
                return "已切到 sandbox 模式:只读工具 + 工作区内写 + Bash 只读命令,其余一律拒绝"
                        + "(该档优先于 --dangerously-skip-permissions)。";
            }
            default -> {
                return "未知模式: " + arg + "。" + usage;
            }
        }
    }

    static void printStatus(ChatProvider provider, Session session,
                            PermissionGate gate, boolean planFeatures, java.io.PrintStream out) {
        out.println("[status]");
        for (String line : statusLines(provider, session, gate, planFeatures,
                System.getenv().getOrDefault("JCC_THEME", "default"))) {
            out.println("  " + line);
        }
    }

    /**
     * 状态行组装(notes/200 D3,round 263):单一口径,输出 5 行(provider/model、权限模式、
     * 会话、上下文占用、主题),不含 [status] 头。
     * <p><b>共同消费方(改签名须同步)</b>:CLI {@link #printStatus} 与 TUI
     * {@code Fullscreen.statusNotice}(notes/228 G42,round 292 补注)。
     * theme 由调用方传入:CLI 取 env,TUI 取运行期 palette(运行期可切,比 env 准)。
     *
     * @return 不可变状态行列表
     */
    public static java.util.List<String> statusLines(ChatProvider provider, Session session,
                                                     PermissionGate gate, boolean planFeatures, String theme) {
        String mode = gate.isBypassAll() ? "bypass(--dangerously-skip-permissions)"
                : gate.isPlanMode() ? "plan(只读探索)"
                : gate.mode() == dev.jclaudecode.tool.PermissionGate.Mode.SANDBOX ? "sandbox(只读+区内写)"
                : gate.mode() == dev.jclaudecode.tool.PermissionGate.Mode.ACCEPT_EDITS ? "acceptEdits(编辑免确认)"
                : "normal";
        // 上下文占用:复用 TokenEstimator(与 footer、/model 分支一致口径,200k 为 JCC_CONTEXT_LIMIT 默认)
        String context = dev.jclaudecode.loop.TokenEstimator.statusText(session.messages(), 200_000);
        return List.of(
                "provider/model: " + provider.info().displayName() + " / " + provider.info().model(),
                "permission mode: " + mode + (planFeatures ? "" : "  (plan 特性未启用)"),
                "session: " + session.sessionId() + " (" + session.messages().size() + " 条消息)",
                "context: " + context,
                "theme: " + theme);
    }

    static String summarize(JsonNode input) {
        if (input == null) {
            return "";
        }
        String flat = input.toString();
        return flat.length() <= 120 ? flat : dev.jclaudecode.tool.TruncateService.safeCut(flat, 120) + "…";
    }

    static void help(PrintStream out) {
        out.println("jClaudeCode " + version() + " —— 终端 AI 编程助手(Java)");
        out.println();
        out.println("亮点:全屏 TUI · MCP 动态工具+信任门 · hooks 六事件 · WebSearch/WebFetch · /goal /sessions /tasks · 无头三协议+--serve");
        out.println("           · BashTool 耗时显示 · Session 路径可读 · 空工具调用可用列表提示");
        out.println();
        out.println("用法:");
        out.println("  jcc                    交互模式(写文件/命令会先询问)");
        out.println("  jcc -p \"<任务描述>\"      headless 单次执行(输出 JSON,供 CI 使用;写操作默认拒绝)");
        out.println("  jcc -p \"<任务>\" --output-format text|json|stream-json");
        out.println("                         无头输出格式(text 纯文本 / json 单行结果(默认) / stream-json 逐行事件流)");
        out.println("  jcc --continue         继续当前项目最近一次会话(等价于自动解析 id 的 --resume)");
        out.println("  jcc -p \"<任务>\" --json-schema <文件|内联JSON>   要求模型只输出符合该 Schema 的 JSON(不合规退出码 5)");
        out.println("  jcc --dangerously-skip-permissions   跳过权限确认(危险!)");
        out.println("  jcc --resume <id|path>  恢复已有会话(交互模式继续对话,沿用原会话模型)");
        out.println("  jcc --model <name>     指定模型(如 claude-sonnet-4-6 / gpt-4o-mini)");
        out.println("  jcc --version          显示版本号");
        out.println("  jcc --plan             启动即进入 plan 模式(只读探索,不修改文件)");
        out.println("  jcc --system-prompt <file>  用文件内容覆盖内置默认系统提示词");
        out.println();
        out.println("交互内斜杠命令:");
        out.println("  /exit 退出(别名 /quit)    /model [模型名] 查看/切换模型");
        out.println("  /compact 手动压缩上下文(摘要+token统计,防溢出上下文窗口)");
        out.println("  /clear   清空会话上下文并重置转写文件(不可逆,压缩点丢弃)");
        out.println("  /rewind [N] 回退最近 N 轮用户输入及其全部产物(默认 1,不可逆)");
        out.println("  /restore [编号] 文件检查点回滚(无参列出;Edit/Write 前自动快照,与 /rewind 正交)");
        out.println("  /diff [路径]  本会话改了哪些文件/改成什么样(基线=该文件最早的检查点快照;只读)");
        out.println("  /todo    查看任务清单(维护由模型经 Todo 工具负责)");
        out.println("  /tasks   查看后台 Bash 任务(状态与日志路径)");
        out.println("  /sessions [rename|rm|find] 会话管理(列表/改名/软删/按内容搜索)");
        out.println("  /cleanup [apply] 会话目录垃圾清理(默认只读报告;apply 才真删空壳目录)");
        out.println("  /export [文件名]  会话导出为 Markdown(默认 jcc-export-<会话id>.md)");
        out.println("  /effort [级别]    会话内调推理强度 minimal|low|medium|high(OpenAI o 系/gpt-5);off 清除;无参查看");
        out.println("  输入里的 @路径 会展开为文件引用块(存在才展开;超 2000 字符截断并指路 Read)");
        out.println("  /models [模型名] 从端点拉取可用模型列表/切换(等效 /model)");
        out.println("  /goal <条件> 开启持续执行(迭代上限内反复推进);/goal status|pause|resume|stop 控制");
        out.println("  /status  状态一览(provider/model、权限模式、会话、上下文占用)");
        out.println("  /doctor  环境自检(配置根/模型来源/密钥掩码/设置与 hooks 各层/扩展清单/MCP/会话);/doctor net 追加端点连通性");
        out.println("  输入里的 @shot.png 或 @img:路径 会作为图片附件发给模型(白名单 png/jpg/jpeg/gif/webp,单张≤5MB,单条≤4张)");
        out.println("  /usage   本会话用量与成本(实测/估算分列;成本需配 JCC_PRICE_*_PER_MTOK)");
        out.println("  /audit [N] [ALLOWED|ASK|DENIED] 查看权限审计日志最近条目(默认 20 条,新→旧)");
        out.println("  /mcp     MCP 连接面板(每 server 状态/清单规模/最近调用延迟/最近错误;TUI 端为精简版)");
        out.println("  /mode [模式] 查看/切换权限模式: default | acceptEdits(编辑免确认) | sandbox(只读+区内写)");
        out.println("  /history 最近输入历史(持久化在 <JCC_HOME|家目录>/.jcc/history)");
        out.println("  /trust-hooks [confirm] 预览并信任项目层 hooks(先看原文;/trust-hooks confirm 落账,下次启动生效)");
        out.println("  /trust-mcp [confirm] 预览并信任项目层 MCP 服务器(未授权的 stdio 子进程不启动;confirm 落账)");
        out.println("  /plan 进入/退出 plan 模式(只读探索,不修改文件)");
        out.println("  /theme [plain|default] 查看/设置 TUI 主题并持久化到项目 settings.json(REPL 设置,TUI 即时生效)");
        out.println("  /init 创建项目 .jclaudecode/ 骨架(settings.json + skills/ commands/ agents/)+ .mcp.json");
        out.println("  /help 本帮助(与 --help 同源;TUI 内 /help 给多行消息区块命令索引)");
        out.println("  ToolSearch <关键词> 搜索已注册工具(按名称或描述子串匹配,大小写不敏感)");
        out.println("    示例: ToolSearch search  →  匹配名称或描述含 \"search\" 的工具");
        out.println();
        out.println("运行中插话与自定义扩展:");
        out.println("  任务运行期间直接输入文本即插话(steer),下一推理回合生效,任务结束残留转排队输入");
        out.println("  自定义命令: ~/.jclaudecode/commands/<名>.md 或 .jclaudecode/commands/<名>.md → /<名> [args] 展开");
        out.println("  自定义技能: ~/.jclaudecode/skills/<名>/SKILL.md → 清单注入系统提示词,模型按需读正文");
        out.println("  子代理: 模型经 task 工具派发只读子任务(Read/Glob/Grep/RepoMap),并行执行");
        out.println("  自定义角色: ~/.jclaudecode/agents/<名>.md 或 .jclaudecode/agents/<名>.md → task 的 subagent 参数");
        out.println("              frontmatter 写 description,正文即该角色的追加指令(只改提示词,不扩权)");
        out.println("界面:真机 tty 下默认全屏 TUI(↑↓滚动/PgUp PgDn 翻页/Ctrl+L 重绘/ESC 退出);JCC_TUI=0 或非 tty 回退区块模式");
        out.println();
        // R503 文档纠偏:此前这行照抄 shell 退出码惯例(2=shell误用/126/127/137/255),
        // 与本类 javadoc 的权威口径(2=参数错误+max_turns,4=预算,5=Schema)矛盾——
        // jcc 进程不产生 126/127/137/255,命令自己的退出码只出现在工具结果文本里
        out.println("退出码:0 成功 / 1 运行错误 / 2 参数错误或 headless 轮数用尽 / 4 超预算 / 5 Schema 不合规 / 130 中断");
        out.println();
        out.println("环境变量:");
        out.println("  ANTHROPIC_API_KEY      必填(API 密钥)");
        out.println("  OPENAI_API_KEY / OPENAI_BASE_URL / OPENAI_MODEL   OpenAI 兼容端点配置(provider=openai 时)");
        out.println("  JCC_PROVIDER           供应商选择:anthropic(默认) / openai");
        out.println("  JCC_MODEL              中立默认模型名(优先于各家 *_MODEL;--model 再覆盖它)");
        out.println("  JCC_HOME               配置/数据根(默认 user.home):<JCC_HOME>/.jclaudecode 放配置与扩展,");
        out.println("                          <JCC_HOME>/.jcc 放会话转写与输入历史");
        out.println("  JCC_CONTEXT_LIMIT      上下文上限 token(默认 200000)");
        out.println("  JCC_AUTO_COMPACT_BUFFER 压缩安全垫 token(默认 20000)");
        out.println("  JCC_TUI                界面模式:1=全屏 TUI(默认) / 0=区块 CLI");
        out.println("  JCC_ANSI               ANSI 颜色:1=启用(默认) / 0=纯文本(适配管道/日志)");
        out.println("  JCC_BASH_DEFAULT_TIMEOUT_MS   Bash 默认超时(默认 120000,上限 600000)");
        out.println("  JCC_BASH_MAX_TIMEOUT_MS       Bash 超时上限(默认 600000)");
        out.println("  JCC_MAX_DIRECT_TOOLS  工具直发上限(默认50),超出时仅发核心工具+ToolSearch按需发现");
        out.println("  JCC_HTTP_PROXY / JCC_HTTPS_PROXY / JCC_NO_PROXY   出网代理(兼容通用 http_proxy/HTTPS_PROXY/no_proxy)");
        out.println("                        形如 http://host:port;no_proxy 逗号分隔支持 主机名/.后缀/*;回环恒直连");
        out.println("  JCC_API_CONNECT_TIMEOUT_MS   建连超时(默认 30000)");
        out.println("  JCC_API_RESPONSE_TIMEOUT_MS  等响应头超时(默认 600000)");
        out.println("  JCC_API_IDLE_TIMEOUT_MS      响应流内最长无数据时间(SSE/网页抓取/MCP POST/OAuth·模型列表;默认 120000;0=关闭看门狗)");
        out.println("  JCC_MCP_STDIO_TIMEOUT_MS     MCP stdio 读一行超时(默认 120000;0=不限)");
        out.println("  JCC_PRICE_INPUT_PER_MTOK / JCC_PRICE_OUTPUT_PER_MTOK   单价(美元/百万 token),用于 /usage 与预算");
        out.println("  JCC_MAX_BUDGET_USD           本会话成本上限,超限即停(headless 退出码 4);未配则不限制");
        out.println("  JCC_OPENAI_INCLUDE_USAGE     流式 usage 上报:官方端点默认开,自建网关需设 1(=0 关闭)");
        out.println("  JCC_REASONING_EFFORT         推理强度 minimal|low|medium|high(OpenAI→reasoning_effort;Anthropic→thinking 预算)");
        out.println("  JCC_ANTHROPIC_THINKING       1=强制开 / 0=强制关 Anthropic 扩展思考(覆盖按模型名的启发式判断)");
        out.println("  JCC_PROMPT_CACHE             Anthropic 提示词缓存断点:1=开启(默认关;官方端点建议开)");
        out.println("  JCC_OPENAI_TOKEN_FIELD       强制输出上限字段名 max_tokens|max_completion_tokens(方言逃生口)");
        out.println("  退出码补充:-p 模式下 4=超 JCC_MAX_BUDGET_USD,5=--json-schema 校验不通过");
        out.println("  JCC_MCP_GET_STREAM     MCP GET 下行流:1=开启(默认) / 0=关闭(纯 POST 模式)");
        out.println("  JCC_SESSION_OLD_DAYS   旧会话天数阈值(默认30),resume 时超龄提示");
        out.println("  JCC_SESSION_MAX_LINES  会话记录数阈值(默认500),超限建议 /compact");
        out.println();
        out.println("MCP 配置:当前目录 .mcp.json,文件缺失→无 MCP");
        out.println("  格式: {\"mcpServers\":{\"github\":{\"command\":\"npx\",\"args\":[\"@modelcontextprotocol/server-github\"]}}}");
        out.println("  认证:支持 Authorization 头(如 OAuth Bearer token);HTTP 传输时构造 headers 传入即可(notes/201)");
        out.println("  401 时可触发 OAuth 授权流(自动开 localhost 回调收 code→换取 token→自动附加 Bearer,notes/174)");
        out.println("  能力:工具调用 + resources 资源读取 + prompts 提示词消费(自动发现)");
    }

    /**
     * JSON 字符串转义的**唯一实现**（R544 收尾）：除 `\\ "` 与 `\n \r \t` 外，其余
     * `U+0000–U+001F` 一律转成反斜杠 + u + 四位十六进制的形式（如 001b）—— 即 JSON 规范要求的
     * 完整集合。（这里刻意不直接拼写那个样例：Java 词法层会连注释一起展开它，写错就编译失败。）
     *
     * <p><b>为何还要再收一次</b>：R544(P1-1) 把默认 headless json 出口改成 Jackson 后，
     * 本类旧的 `escape` 停在“只转三个控制符”的不完备形态，而且**还有四条测试给它背书**；
     * 下一个调用者会不知不觉踩回同一个洞。同时 `HeadlessHttpServer.jsonString` 是第三份口径。
     * 现三份收成一份：本方法是唯一实现，`escape`/`jsonString`/`HeadlessHttpServer.jsonString` 均委托过去。
     * 新代码请直接调用本方法（或干脆用 Jackson `ObjectNode`，见 HeadlessOutput）。
     */
    static String jsonEscape(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format(java.util.Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }

    /** 历史名字，保留给既有调用与测试；行为已收口到 {@link #jsonEscape}（以前只转 `\n \r \t`，会产出非法 JSON）。 */
    static String escape(String s) {
        return jsonEscape(s);
    }

    static String jsonString(String s) {
        return "\"" + jsonEscape(s) + "\"";
    }

    /**
     * 运行时版本:优先读 jar Manifest 的 Implementation-Version(shade 写入,pom 单一来源);
     * 非打包环境(IDE/测试)回退到 pom 属性一致的常量。
     */
    static String version() {
        String v = Cli.class.getPackage().getImplementationVersion();
        return (v == null || v.isBlank()) ? "0.8.0-dev" : v;
    }
}
