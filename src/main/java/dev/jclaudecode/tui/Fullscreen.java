package dev.jclaudecode.tui;

import dev.jclaudecode.llm.ChatProvider;
import dev.jclaudecode.loop.AgentLoop;
import dev.jclaudecode.loop.Approver;
import dev.jclaudecode.loop.ToolObserver;
import dev.jclaudecode.mcp.McpClient;
import dev.jclaudecode.mcp.McpConfig;
import dev.jclaudecode.mcp.McpPromptTool;
import dev.jclaudecode.mcp.McpResourceTool;
import dev.jclaudecode.mcp.McpTool;
import dev.jclaudecode.mcp.StdioTransport;
import dev.jclaudecode.mcp.Transports;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.tool.PermissionGate;
import dev.jclaudecode.tool.ToolRegistry;
import org.jline.terminal.Attributes;
import org.jline.terminal.Terminal;
import org.jline.terminal.TerminalBuilder;
import org.jline.utils.InfoCmp;
import org.jline.utils.NonBlockingReader;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 全屏区块式 TUI(v0.4 SP2a,ADR-008)。
 * - JLine 终端层(raw 模式/尺寸/输入),自研行缓冲差分渲染(Layout);
 * - 工作线程跑 AgentLoop,主线程读键+渲染;Listener/ToolObserver 回调接到 UiState;
 * - 非 tty / JCC_TUI=0 / 初始化失败 → Cli 回退区块模式(SP1)。
 *
 * <p><b>线程模型</b>:
 * <ul>
 *   <li><b>主线程</b>:事件循环 {@link #loop()}。做三件事——读键({@link Keys#read})、
 *       处理按键/应答权限、按需渲染一帧。它<u>从不</u>执行模型调用,
 *       这样流式输出到达时屏幕仍能刷新、Ctrl+C 仍能响应。</li>
 *   <li><b>worker 线程</b>({@code worker}):跑 {@code AgentLoop.runOnce},
 *       通过 {@code ToolObserver} 与流式回调把增量写进 {@link UiState},
 *       写完只置一个脏标记({@code dirty}),不直接碰终端——避免两个线程竞争写 stdout。</li>
 *   <li><b>权限协作</b>:worker 需要用户确认时提交一个 {@link PermRequest} 并
 *       {@code wait()};主线程读键后写入结果并 {@code notifyAll()}。
 *       这样"读键"始终只有主线程一个持有者。</li>
 * </ul>
 *
 * <p><b>终端生命周期</b>(必须成对,否则用户终端会"坏掉"):
 * <ol>
 *   <li>进入:{@code enterRawMode()} + {@code enter_ca_mode}(切备用屏幕)+
 *       {@code cursor_invisible};同时<u>保存进入前的 {@code Attributes}</u>;</li>
 *   <li>退出:{@link #close()} 里 {@code exit_ca_mode} + {@code cursor_visible},
 *       再<u>还原 Attributes</u>,最后 {@code terminal.close()}。</li>
 * </ol>
 * 不还原的后果很严重:用户退出后终端停在 raw 模式(不回显输入、Ctrl+C 失效),
 * 只能手工执行 {@code reset}。详见 {@link #savedAttributes} 的注释。
 *
 * <p><b>resize 处理</b>:{@link #refreshSizeIfNeeded()} 每轮比对终端尺寸与上次记录,
 * 不一致时清屏并置脏标记,下一帧按新尺寸整体重绘。选"清屏重建"而不是"增量重排",
 * 因为终端宽度变化会导致所有区块重折行,增量重排的复杂度远高于一次全量重绘,
 * 而 resize 本身是低频操作。
 *
 * <p><b>协作方</b>:{@link Keys}(键解析)、{@link Layout}(行缓冲与差分)、
 * {@link UiState}(共享渲染状态)、{@link Palette}(主题)、
 * {@code dev.jclaudecode.loop.AgentLoop}、{@code dev.jclaudecode.mcp.McpClient}。
 * 失败时由 {@code Cli} 回退到区块模式。
 */
public final class Fullscreen implements AutoCloseable {

    /** 翻页步长(PgUp/PgDn 一次滚动的行数)。 */
    private static final int PAGE = 10;

    private ChatProvider provider;
    private final ToolRegistry tools;
    private final PermissionGate gate;
    private final Session session;
    private final Path cwd;
    private final boolean bypass;
    /**
     * 批次 7 §2.13:会话级 Hooks(Cli.run 顶层加载一次后经 runAll 注入)。
     * 主 loop 的 newLoop、每次用户输入的 onUserPromptSubmit、/model 重建重注册 TaskTool
     * 全部共用这一实例,不再各自 Hooks.load(cwd);配合 Hooks.sessionStart 实例级幂等,
     * 一个 TUI 会话恰好 load 一次、恰好 fire 一次。
     */
    private final dev.jclaudecode.tool.Hooks sessionHooks;

    private Terminal terminal;
    /**
     * 进入全屏前的终端属性:退出时必须还原,否则用户终端停留在 raw 模式。
     *
     * <p>为什么必须自己保存:JLine 的 {@link Terminal} 只有 {@code enterRawMode()},
     * <b>没有</b>对应的 {@code leaveRawMode()}——{@code close()} 只关闭流,不还原属性。
     * 于是不保存/还原就会让用户在退出后得到一个"哑"终端:输入不回显、Ctrl+C 失效、
     * 换行行为异常,只能靠 {@code reset} 命令救回来。
     */
    private Attributes savedAttributes;
    private NonBlockingReader reader;
    private AgentLoop loop;
    private final UiState state = new UiState();
    private final AtomicBoolean running = new AtomicBoolean(true);
    private final AtomicBoolean dirty = new AtomicBoolean(true);
    private final AtomicReference<UiState.Block> currentAssistant = new AtomicReference<>();
    private Thread worker;
    private final List<McpClient> mcpClients = new ArrayList<>();
    /** 权限询问(SP2b 协作式):worker 提交请求并等待,主线程读键后应答。 */
    private volatile PermRequest permRequest;
    /** 主题(SP2c):默认取 JCC_THEME;/theme 会话内切换。 */
    private Palette palette = Palette.fromEnv();
    private int lastWidth = -1;
    private int lastHeight = -1;
    /** TUI 输入历史落盘通道(notes/284 G51,round 348);构造器保证非 null(null→disabled)。 */
    private final dev.jclaudecode.cli.InputHistory history;

    /**
     * 私有构造:只做字段赋值,不碰终端。
     *
     * <p>终端的获取与 raw 模式切换推迟到 {@link #loop()},这样"构造"永远不会失败,
     * 失败的只是"运行"——{@link #runAll} 的 try-with-resources 才能可靠地兜住清理。
     */
    private Fullscreen(ChatProvider provider, ToolRegistry tools, PermissionGate gate,
                       Session session, Path cwd, boolean bypass) {
        this(provider, tools, gate, session, cwd, bypass, null);
    }

    /**
     * 测试工厂(notes/273 D2,round 338):注入终端构造实例,供分支集成测试(G48/G26 解阻)
     * 使用;生产路径一律走 {@link #runAll}(系统终端)。
     *
     * @param terminal 注入的终端(测试用 dumb 终端);null 时 loop() 会自建系统终端
     */
    static Fullscreen forTest(ChatProvider provider, ToolRegistry tools, PermissionGate gate,
                              Session session, Path cwd, boolean bypass, Terminal terminal) {
        return new Fullscreen(provider, tools, gate, session, cwd, bypass, terminal);
    }

    /** 测试工厂重载(round 348,G51):注入历史通道,供 G51 落盘断言使用。 */
    static Fullscreen forTest(ChatProvider provider, ToolRegistry tools, PermissionGate gate,
                              Session session, Path cwd, boolean bypass, Terminal terminal,
                              dev.jclaudecode.cli.InputHistory history) {
        return new Fullscreen(provider, tools, gate, session, cwd, bypass, terminal, history);
    }

    /** 包私有访问器(round 338):分支集成测试读取 state.notice(与 forTest 同为测试缝隙)。 */
    UiState stateForTest() {
        return state;
    }

    /** 包私有访问器(round 528):/exit 分支测试断言 running 已置 false(与 stateForTest 同款测试缝隙)。 */
    boolean runningForTest() {
        return running.get();
    }

    /**
     * 测试缝隙(P0-1 权限确认交互补测):原样返回 {@link #approver()} 的结果。
     *
     * <p>为什么需要:权限提示是全仓唯一"用户按一个键就决定是否放行命令"的入口,但它此前
     * 只能经 {@link #loop()} 驱动,而 loop() 需要真实终端与真实 worker —— 于是
     * {@code wait/notifyAll} 这段跨线程协商 0 覆盖。本方法只改可见性,<b>不改任何行为</b>:
     * bypass 时同样返回 {@code alwaysAllow},否则返回同一个匿名协作式 approver。
     *
     * <p>生产代码不使用本方法(只经 {@code newLoop} 调 {@code approver()}),
     * 与 {@link #stateForTest()} / {@link #runningForTest()} 同款测试缝隙。
     *
     * @return 与生产路径完全相同的权限确认器
     */
    Approver approverForTest() {
        return approver();
    }

    /**
     * 测试缝隙(P0-1):当前是否有挂起的权限请求。
     *
     * <p>测试要先确认 worker 已提交请求,再去应答 —— 否则键会落到
     * {@link #resolvePermissionIfPending} 的"无挂起请求"分支而丢失,worker 将永久 {@code wait()}。
     *
     * @return true 表示 worker 已提交请求、尚待主线程应答
     */
    boolean hasPendingPermissionForTest() {
        return permRequest != null;
    }

    /**
     * 测试缝隙(P0-1):暴露主线程应答入口,与 {@link #loop()} 内调用的是同一个方法。
     *
     * @param key 本次读到的键(可为 null,语义同生产路径:非 CHAR/无法识别一律 DENY)
     * @return 同 {@link #resolvePermissionIfPending}
     */
    boolean resolvePermissionIfPendingForTest(Keys.Key key) {
        return resolvePermissionIfPending(key);
    }

    /**
     * 可注入构造器(notes/273,round 337):测试经 {@code terminal} 注入 jline dumb 终端
     * (非 system,不碰真实 tty)以驱动分支逻辑;生产路径传 {@code null},loop() 自行构建
     * 系统终端,行为与旧构造器完全一致。
     *
     * @param terminal 预建终端(测试用);null 表示由 loop() 构建系统终端
     */
    private Fullscreen(ChatProvider provider, ToolRegistry tools, PermissionGate gate,
                       Session session, Path cwd, boolean bypass, Terminal terminal) {
        this(provider, tools, gate, session, cwd, bypass, terminal, null);
    }

    /**
     * 全参构造器(round 348,G51):{@code history} 为 TUI 输入历史落盘通道——
     * 生产路径(runAll)显式传 {@link dev.jclaudecode.cli.InputHistory#defaultHistory()}
     * (TUI 下 System.console() 语义不可靠,不靠探测);测试/旧签名传 null → disabled() 零操作。
     *
     * <p>批次 7 §2.13:本 8 参构造保留原签名,仅供 forTest / 旧调用方使用,自行加载一次
     * 会话级 Hooks;生产路径走下面 9 参构造,由 Cli.run 顶层注入共享实例,不重复 load。
     */
    private Fullscreen(ChatProvider provider, ToolRegistry tools, PermissionGate gate,
                       Session session, Path cwd, boolean bypass, Terminal terminal,
                       dev.jclaudecode.cli.InputHistory history) {
        this(provider, tools, gate, session, cwd, bypass, terminal, history,
                dev.jclaudecode.tool.Hooks.load(cwd.toAbsolutePath().normalize()));
    }

    /** 批次 7 §2.13 会话级全参构造:直接复用外层注入的 {@code sessionHooks},不 Hooks.load。 */
    private Fullscreen(ChatProvider provider, ToolRegistry tools, PermissionGate gate,
                       Session session, Path cwd, boolean bypass, Terminal terminal,
                       dev.jclaudecode.cli.InputHistory history,
                       dev.jclaudecode.tool.Hooks sessionHooks) {
        this.provider = provider;
        this.tools = tools;
        this.gate = gate;
        this.session = session;
        this.cwd = cwd;
        this.bypass = bypass;
        this.terminal = terminal;
        this.history = history == null ? dev.jclaudecode.cli.InputHistory.disabled() : history;
        this.sessionHooks = sessionHooks;
    }

    /**
     * 是否可用全屏:真实 tty + ANSI 开启 + JCC_TUI 未禁用。
     *
     * <p>{@link System#console()} 为 {@code null} 意味着 stdout 被重定向(管道/CI/IDE),
     * 此时进入 raw 模式没有意义且可能挂住,因此必须优先排除。
     *
     * @return {@code true} 表示可以尝试进入全屏模式
     */
    public static boolean supported() {
        if (System.console() == null) {
            return false;
        }
        if (!Tui.enabled()) {
            return false;
        }
        String tui = System.getenv("JCC_TUI");
        return !"0".equals(tui) && !"false".equalsIgnoreCase(tui);
    }

    /**
     * 入口:构建全屏应用并跑事件循环;任何初始化失败抛 IOException,由 Cli 回退。
     *
     * <p>用 try-with-resources 保证无论正常退出还是异常,{@link #close()} 都会执行,
     * 从而还原终端属性与备用屏幕——这是"终端不会被搞坏"的关键。
     *
     * @param provider 对话 provider
     * @param tools    已注册工具的注册表(会被继续注册 MCP 工具)
     * @param gate     权限开关(plan 模式等)
     * @param session  会话(消息会持续落盘)
     * @param cwd      当前工作目录(用于加载 .mcp.json)
     * @param bypass   是否跳过权限确认
     * @return 事件循环结束后的退出码(正常为 0)
     * @throws IOException          终端构建失败(非 tty、dumb 终端等),调用方应回退区块模式
     * @throws InterruptedException 事件循环被中断
     */
    public static int runAll(ChatProvider provider, ToolRegistry tools, PermissionGate gate,
                             Session session, Path cwd, boolean bypass) throws IOException, InterruptedException {
        // 批次 7 §2.13:无顶层装配的旧签名自行加载一次会话级实例,委托给 7 参重载。
        // 原 6 参 public 签名不变;生产路径由 Cli.run 走下面的 7 参重载注入共享实例。
        return runAll(provider, tools, gate, session, cwd, bypass,
                dev.jclaudecode.tool.Hooks.load(cwd.toAbsolutePath().normalize()));
    }

    /**
     * 批次 7 §2.13 会话级重载:Cli.run 顶层已加载的 {@code sessionHooks} 直接注入 Fullscreen,
     * 主 loop / onUserPromptSubmit / /model 重注册全部共用,不再各自 Hooks.load(cwd)。
     */
    public static int runAll(ChatProvider provider, ToolRegistry tools, PermissionGate gate,
                             Session session, Path cwd, boolean bypass,
                             dev.jclaudecode.tool.Hooks sessionHooks) throws IOException, InterruptedException {
        // 生产路径显式传 defaultHistory(notes/284 G51,round 348):TUI 下 System.console()
        // 语义不可靠,不靠探测;测试经 forTest/旧构造器传 null → disabled 零操作
        try (Fullscreen app = new Fullscreen(provider, tools, gate, session, cwd, bypass, null,
                dev.jclaudecode.cli.InputHistory.defaultHistory(), sessionHooks)) {
            // 主题持久化接线(notes/296 D2,round 360):settings.json theme 字段优先于 env;
            // palette 为实例字段(默认 fromEnv),启动时按 settings 覆盖。
            // R517(整体审查):必须走 projectSettingsForRead —— 此前硬编码旧路径 .jcc/settings.json,
            // 而 /theme 写入端(JccPaths.projectSettingsFile)是新位置 .jclaudecode/settings.json,
            // 读写两端不一致导致 TUI 下主题持久化永远不生效(每次重启回落默认)。
            app.palette = Palette.from(dev.jclaudecode.JccPaths.projectSettingsForRead(cwd));
            return app.loop();
        }
    }

    /**
     * 主事件循环:读键 → 处理 → 按需渲染,直到 {@code running} 被置 false。
     *
     * @return 固定返回 0(退出路径由按键控制,不由异常区分)
     * @throws IOException 终端读写失败
     */
    private int loop() throws IOException {
        // 可注入缝隙(notes/273/274,round 337):测试注入的 terminal 非 null 时不 build,
        // 也不碰 raw mode/attributes(测试驱动路径不经真实终端属性)
        if (terminal == null) {
            enterTuiMode(TerminalBuilder.builder().system(true).dumb(false).build());
        }
        // header:模型/会话
        state.model = provider.info().model();
        state.session = shortSession(session);
        connectMcp();

        Layout.Frame last = null;
        while (running.get()) {
            Keys.Key key = Keys.read(reader);
            if (key != null && !resolvePermissionIfPending(key)) {
                handle(key);
            }
            // 审查 §2.6(round 489):尺寸变化时必须丢弃差分基准。
            // 否则 compose 仍按旧高度出帧 → 新帧与 last 逐行相同 → diff 为空 →
            // 物理屏刚被 clear_screen 清空却没有任何重绘 → 用户看到整屏空白,
            // 直到下一次按键改变状态。置 last=null 后走全量重绘分支。
            if (refreshSizeIfNeeded()) {
                last = null;
            }
            if (dirty.get() || key != null) {
                dirty.set(false);
                Layout.Frame frame;
                synchronized (state) {
                    PermRequest pending = permRequest;
                    state.permissionText = pending == null ? ""
                            : "⚠ 允许执行 " + pending.spec.name() + "? [y=一次 / s=会话 / p=永久(Bash) / n=拒绝]";
                    frame = Layout.compose(last == null ? terminal.getHeight() : lastHeight(),
                            terminal.getWidth(), state, true, palette);
                }
                List<Layout.Diff> diffs = Layout.diff(last, frame);
                for (Layout.Diff d : diffs) {
                    terminal.writer().print("\u001B[" + (d.row() + 1) + ";1H\u001B[2K" + d.content());
                }
                terminal.flush();
                last = frame;
                lastWidth = terminal.getWidth();
                lastHeight = terminal.getHeight();
            }
        }
        return 0;
    }

    /**
     * 进入 TUI 模式:保存终端属性 → 切 raw 模式 → 备用屏幕 → 隐藏光标 → 开启括号粘贴 → 取 reader。
     *
     * <p><b>为什么单独成方法</b>(P1-4):进入({@code enterTuiMode})与退出({@link #close()})
     * 是一对**必须成对且顺序正确**的操作 —— 少还原一样,用户终端就停在异常状态。此前这段
     * 内联在 {@code loop()} 的 {@code if (terminal == null)} 分支里,而注入终端的测试路径
     * 刻意不进这个分支,于是"进入/退出是否配对"完全无法验证。抽出来之后生产路径与测试路径
     * 走**同一份实现**,差别只在终端从哪来。
     *
     * <p>JLine 的 Terminal 没有 {@code leaveRawMode()}:{@code close()} 只关闭流、不还原属性。
     * 必须先 {@link Terminal#getAttributes()} 存档,退出时再 {@code setAttributes} 还原 ——
     * 否则终端停在 raw 模式(不回显、Ctrl+C 失效),用户只能 {@code reset}。
     *
     * @param term 要接管的终端(生产为系统终端,测试为注入的流式终端)
     * @throws IOException 切换 raw 模式或取 reader 失败
     */
    private void enterTuiMode(Terminal term) throws IOException {
        this.terminal = term;
        this.savedAttributes = term.getAttributes();
        term.enterRawMode();
        term.puts(InfoCmp.Capability.enter_ca_mode);
        term.puts(InfoCmp.Capability.cursor_invisible);
        // R459:开启括号粘贴模式——支持的终端(Windows Terminal/iTerm2/kitty 等)
        // 粘贴时以 ESC[200~...ESC[201~ 包裹,多行/emoji 一次进输入框不触发提交;
        // 不支持的终端不发该序列,行为与从前完全一致(安全降级)
        term.writer().print("\u001B[?2004h");
        term.flush();
        this.reader = term.reader();
    }

    /**
     * 测试缝隙(P1-4/P1-5):让<b>注入的</b>终端走与生产完全相同的进入流程。
     *
     * <p>只改可见性 —— 内部调的就是 {@link #enterTuiMode} 这个生产方法,不是复制品。
     * 注入终端的测试必须显式调用它,才能同时验证"进入序列"与 {@link #close()} 的还原序列
     * 是否配对;不调用时行为与从前一致(不碰 raw mode / attributes)。
     *
     * @throws IOException 切换 raw 模式失败
     */
    void enterTuiModeForTest() throws IOException {
        enterTuiMode(terminal);
    }

    /**
     * 测试缝隙(P1-5):原样调用 {@link #loop()},供事件循环级测试驱动。
     *
     * <p>{@code loop()} 是私有方法且此前只有 {@code runAll} 一条调用链 —— 而 {@code runAll}
     * 会自建系统终端,测试无法介入。本方法只改可见性,不改行为。
     *
     * @return 事件循环结束后的退出码(正常为 0)
     * @throws IOException 终端读写失败
     */
    int loopForTest() throws IOException {
        return loop();
    }

    /**
     * 上一帧使用的终端高度。
     *
     * @return 上次渲染时的行数;首帧前为 -1
     */
    private int lastHeight() {
        return lastHeight;
    }

    /**
     * 终端尺寸变化时清屏并置脏标记,让下一帧按新尺寸整体重绘。
     *
     * <p><b>返回尺寸是否变化</b>(审查 §2.6):调用方据此丢弃差分基准
     * ({@code last = null})。只清屏不重置基准是不够的 ——
     * 清屏后按旧尺寸重算的帧与上一帧完全一致,差分渲染什么都不会输出,
     * 屏幕就停在"刚被清空"的状态。
     *
     * @return true 表示本轮检测到尺寸变化(调用方应强制全量重绘)
     * @throws IOException 清屏失败
     */
    private boolean refreshSizeIfNeeded() throws IOException {
        if (terminal.getWidth() != lastWidth || terminal.getHeight() != lastHeight) {
            // 尺寸变化:清空重建(简单策略)
            terminal.puts(InfoCmp.Capability.clear_screen);
            terminal.flush();
            dirty.set(true);
            return true;
        }
        return false;
    }

    /**
     * 分发一个按键到对应动作(运行在主线程)。
     *
     * <p>未被任何 case 覆盖的键类型落入 {@code default},该分支<u>不做任何事</u>
     * (连脏标记都不置),因为无副作用的键不值得触发一次全帧重绘。
     *
     * @param key 已解析的逻辑键;为 {@code null} 会在 {@code key.type()} 处 NPE,
     *            调用方已保证非 null
     */
    private void handle(Keys.Key key) {
        switch (key.type()) {
            case CHAR -> insertChar(key.code());
            case ENTER -> submit();
            case BACKSPACE -> deleteChar();
            // Delete 键(notes/338 修 P1):此前 ESC[3~ 被误解析成裸 ESC,按一下就直接退出应用
            case DELETE -> deleteForward();
            case UP -> scrollBy(-1);
            case DOWN -> scrollBy(1);
            case PAGE_UP -> scrollBy(-PAGE);
            case PAGE_DOWN -> scrollBy(PAGE);
            case CTRL_L -> dirty.set(true);
            case TAB -> {
                state.panelOpen = !state.panelOpen;
                dirty.set(true);
            }
            case HOME -> {
                state.scroll = 0;
                dirty.set(true);
            }
            case END -> {
                state.scroll = Integer.MAX_VALUE;
                dirty.set(true);
            }
            case LEFT -> moveCursor(-1);
            case RIGHT -> moveCursor(1);
            case ESC -> {
                if (!state.busy) {
                    running.set(false);
                } else {
                    // R457(G84):运行中 ESC = 请求取消当前轮(协作式——provider 读循环
                    // 每帧轮询取消标志,流中断后已生成的部分输出保留落盘)。
                    // Ctrl+C 的退出语义不变,两者分工:ESC 停本轮,Ctrl+C 停程序。
                    if (loop != null) {
                        loop.cancelCurrentTurn();
                    }
                    state.notice = "(已请求取消当前轮,等待流中断…)";
                }
            }
            case CTRL_C -> {
                if (state.busy) {
                    state.notice = "(运行中,ESC 等待完成或稍后再试)";
                } else {
                    running.set(false);
                }
            }
            case ALT_ENTER -> insertChar('\n');
            case PASTE -> {
                if (key.payload() != null) {
                    insertText(key.payload());
                }
            }
            default -> {
                // 其余键类型暂不处理(如 CTRL_U 等)。
                // 注意:TAB(折叠工具面板)、LEFT/RIGHT(移动输入光标)已在上方 case 中实现,
                // 不会走到这里;此处覆盖的是尚未接入动作的类型。
            }
        }
    }

    /**
     * 在光标处插入一个字符。
     *
     * @param c 字符码点(由 {@link Keys#charKey} 传入,已是解码后的完整码点)
     */
    private void insertChar(int c) {
        if (c < 0 || c > Character.MAX_CODE_POINT) {
            return;
        }
        // 审查批次 9 严重 1:原先只接受 0..0xFFFF,增补平面(emoji 等)被静默丢弃。
        // 但渲染侧 Layout 早已是码点感知的(codePointAt + charCount + charWidth 的
        // emoji 宽度表,Layout.java:379/406/503),缺的只是输入侧这一环 —— 纪律做
        // 在一处、漏在另一处。此处按码点补全代理对,cursor 按实际 char 数推进,
        // 与 state 的 char 下标模型保持一致。
        String s = new String(Character.toChars(c));
        int pos = Math.min(state.cursor, state.input.length());
        state.input = state.input.substring(0, pos) + s + state.input.substring(pos);
        state.cursor = pos + s.length();
        clearNoticeOnInput();
        dirty.set(true);
    }

    /**
     * 用户一按键就清掉上一条 notice(审查 §3.1,round 508)。
     *
     * <p>notice 会<b>整行取代</b>输入行渲染(见 {@code Layout} 的 {@code inputPrefix}),
     * 若不在输入时清掉,用户之后敲的字符全被旧提示遮住 —— 屏幕上看不到自己在输入什么
     * (盲打),直到按 ENTER 才"突然"提交。此前唯一的清空点是 {@code submit()},
     * 故 {@code /usage}、{@code /help}、{@code /theme} 之后必然复现。
     */
    private void clearNoticeOnInput() {
        if (!state.notice.isEmpty()) {
            state.notice = "";
        }
    }

    /**
     * R459:在光标处插入一段文本(括号粘贴)。不做 BMP 过滤(emoji 应可粘贴),
     * 换行原样进输入框(bracketed paste 语义:粘贴内容不触发提交)。
     *
     * <p>包可见而非 private:测试用它模拟"用户敲了字符",以断言 notice 会被清掉
     * (审查 §3.1,round 508)。
     */
    void insertText(String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        int pos = Math.min(state.cursor, state.input.length());
        state.input = state.input.substring(0, pos) + text + state.input.substring(pos);
        state.cursor = pos + text.length();
        clearNoticeOnInput();
        dirty.set(true);
    }

    /** 删除光标前一个字符(Backspace);运行中输入为空或光标在行首时无操作。 */
    private void deleteChar() {
        if (state.input.isEmpty()) {
            return;
        }
        int pos = Math.min(state.cursor, state.input.length());
        if (pos == 0) {
            return;
        }
        state.input = state.input.substring(0, pos - 1) + state.input.substring(pos);
        state.cursor = pos - 1;
        clearNoticeOnInput();
        dirty.set(true);
    }

    /**
     * 删除光标处的字符(Delete 键,notes/338):与 {@link #deleteChar}(Backspace,删光标前)
     * 互为反向;光标已在末尾时无操作。
     */
    private void deleteForward() {
        if (state.input.isEmpty()) {
            return;
        }
        int pos = Math.max(0, Math.min(state.cursor, state.input.length()));
        if (pos >= state.input.length()) {
            return;
        }
        state.input = state.input.substring(0, pos) + state.input.substring(pos + 1);
        clearNoticeOnInput();
        dirty.set(true);
    }

    /**
     * 左右移动输入光标(结果钳到 {@code [0, input.length()]})。
     *
     * @param delta 位移量,负数向左、正数向右
     */
    private void moveCursor(int delta) {
        state.cursor = Math.max(0, Math.min(state.input.length(), state.cursor + delta));
        dirty.set(true);
    }

    /**
     * 滚动消息区(结果钳到非负;上界由 {@link Layout} 在渲染时按实际行数钳定)。
     *
     * @param delta 位移行数,负数向上、正数向下
     */
    private void scrollBy(int delta) {
        state.scroll = Math.max(0, state.scroll + delta);
        dirty.set(true);
    }

    /**
     * 提交当前输入行:清空输入 → 先试斜杠命令 → 否则起 worker 跑任务。
     *
     * <p>运行中有任务时直接返回(不接受新输入),避免并发跑两个 AgentLoop
     * 争抢同一个会话与终端。
     */
    /** 提交一行输入(round 338 起包私有):分支集成测试直接驱动本方法(notes/275);
     *  生产路径仅 ENTER 键处理调用。 */
    void submit() {
        if (state.busy) {
            // 运行中插话(notes/321,学自 soloncode-ref SteerInterceptor):
            // busy 时输入不再直接丢弃,转为插话进邮箱,由 AgentLoop 在下一推理回合注入;
            // 任务已结束(loop 为 null 或 worker 已退出)时入箱的插话由出口兜底转排队输入。
            // R532(第 5 批):输入编辑不再因 busy 早退,steer 分支恢复可达。
            String text = state.input.strip();
            state.input = "";
            state.cursor = 0;
            if (text.isEmpty()) {
                state.notice = "(任务运行中;输入文本可插话,ESC 取消当前轮)";
            } else if (text.startsWith("/")) {
                // R534 复审 P1:goal 在后台跑 runLoop 期间 busy 恒为真,原先"一律拒绝"
                // 让 /goal status|pause|stop 整组控制命令不可达 —— ESC 又只取消单轮,
                // 用户只能等满迭代上限。控制命令只读写状态、不跑 runLoop,必须放行;
                // 其余斜杠命令仍拒绝(避免被当插话发给模型)。
                if (isGoalControlCommand(text) && goalRunner != null && goalRunner.active()) {
                    slashCommand(text);
                } else {
                    state.notice = "(任务运行中不执行斜杠命令;按 ESC 取消当前轮,任务结束后再操作)";
                }
            } else if (this.loop != null && this.loop.steer(text)) {
                state.notice = "(插话已提交,将在下一轮生效)";
            } else {
                state.notice = "(任务运行中,输入未生效;按 ESC 取消当前轮)";
            }
            dirty.set(true);
            return;
        }
        String text = state.input.strip();
        state.input = "";
        state.cursor = 0;
        state.notice = "";
        if (text.isEmpty()) {
            return;
        }
        if (slashCommand(text)) {
            return;
        }
        // 目标模式拦截(notes/348,轮23):goal 活跃时普通输入转插话语义与 REPL 一致——
        // 但 busy 分支已在上面返回,能走到这里的活跃 goal 只可能是 PAUSED/BLOCKED/
        // 异常中断(PURSUING 但 runLoop 已退出)。此时没有可插话的 runLoop,
        // 输入会由 startWorker 起一轮普通对话,文案必须如实说明(R532 复审)。
        if (goalRunner != null && goalRunner.active()) {
            state.notice = "[目标模式未运行] " + goalRunner.statusLine()
                    + " — 本次输入作为普通对话执行;恢复: /goal resume;放弃: /goal stop";
        }
        // 自定义命令展开(notes/325,轮5):内置命令未命中后查 commands/<name>.md;
        // 命中以展开正文作为用户消息;未命中原样走模型对话(与 REPL 同口径)
        String expanded = dev.jclaudecode.cli.Skills.expandCommand(text, cwd);
        String effective = expanded != null ? expanded : text;
        // @文件引用展开(notes/373,阶段十 G61):与 REPL 同一 AtMention,不造第二口径
        // @文件/@图片展开(notes/385):图片走附件通道,与 REPL 同一实现
        dev.jclaudecode.cli.AtMention.Expanded mention =
                dev.jclaudecode.cli.AtMention.expandWithImages(cwd, effective);
        effective = mention.text();
        if (!mention.warnings().isEmpty()) {
            state.notice = String.join("; ", mention.warnings());
        }
        // UserPromptSubmit hook(notes/382,阶段十一 G70):与 REPL 同口径同一实现;
        // 拒绝时只提示理由、不再起 worker(输入没进模型,不产生任何会话记录)
        // 批次 7 §2.13:复用会话级实例,不再每次用户输入都 Hooks.load(cwd)
        dev.jclaudecode.tool.Hooks.PromptVerdict verdict =
                sessionHooks.onUserPromptSubmit(effective);
        if (verdict.blocked()) {
            state.notice = "已被 UserPromptSubmit hook 拒绝: " + verdict.blockReason();
            dirty.set(true);
            return;
        }
        if (verdict.extraContext() != null) {
            effective = effective + "\n\n" + verdict.extraContext();
        }
        // TUI 输入落历史(notes/284 G51,round 348):与 REPL 同口径,跨会话连续性;
        // history 字段由构造器保证非 null(null → disabled 零操作)
        history.append(text);
        // notice 一次性渲染,worker 结束后被结果提示覆盖——每轮仅在超限时提示一次
        long lineCount = session.messages().size() + session.compactions().size();
        long maxLines = dev.jclaudecode.cli.Cli.parseLongOr(System.getenv("JCC_SESSION_MAX_LINES"), 500);
        String hint = segmentHint(lineCount, maxLines);
        if (hint != null) {
            state.notice = hint;
        }
        startWorker(effective, mention.images());
    }

    /**
     * 处理斜杠命令:/exit /compact /model;返回 true 表示已消费。
     *
     * <p>第 20 批改为包内可见:作为可测 seam 供斜杠命令矩阵测试直接驱动
     * (与 {@link #submit()} / {@link #stateForTest()} 同款测试缝隙,不改任何行为)。
     *
     * @param text 已 strip 的输入文本
     * @return {@code true} 表示输入是斜杠命令且已处理,调用方不应再起 worker
     */
    boolean slashCommand(String text) {
        // R527(阶段 5 后续/TUI 第 1 步):原 419 行 if 链拆成「命令表 + 独立 handler」。
        // 分支体、匹配条件、**判定顺序**均逐字保留 —— 本次是纯结构搬迁,零行为变化。
        // 顺序敏感(例如 /models 必须先于 /model);表项顺序即原 if 链顺序,不要重排。
        for (SlashCommand cmd : slashCommands()) {
            if (cmd.match().test(text)) {
                return cmd.handle().test(text);
            }
        }
        // 未知命令兜底(审查批次 10 严重 1 修复):slash 开头却没匹配上面任何一条时,
        // 以前直接返回未处理,于是原文被当普通用户消息**发给模型**。后果有三:
        // ① 白烧一个回合;② 污染会话转写,日后 /history 里出现伪命令;
        // ③ 模型可能自己"脑补"出该命令的含义并照着编造行为。
        // 带参数的合法命令尤其容易踩:各分支多写作"完全相等"或"以 kill 开头"两种形态,
        // 于是 "/tasks xyz"、"/model xxx yy" 之类全部漏网。
        // REPL 侧本来就有等价处理(未知斜杠命令会提示用法),这里补齐 TUI 侧。
        if (text.startsWith("/")) {
            // R532(第 5 批):自定义命令也以 / 开头。此前未知命令兜底在
            // Skills.expandCommand 之前返回 true,导致 TUI 的 /<cmd> 永远被拦截。
            // 命中自定义命令时交回 submit,由它展开为普通任务。
            if (dev.jclaudecode.cli.Skills.expandCommand(text, cwd) != null) {
                return false;
            }
            String word = text.split("\\s+", 2)[0];
            state.notice = "未知命令: " + word + "(输入 /help 查看可用命令)";
            dirty.set(true);
            return true;
        }
        return false;
    }

    /**
     * 斜杠命令表项:{@code match} 决定是否命中,{@code handle} 返回"是否已处理"。
     *
     * <p>为什么用表而不是 if 链:原 {@code slashCommand} 是 419 行(占本类 27%)的单体 if 链,
     * 每个分支都无法单独驱动 —— 要验一条命令就得把整个渲染循环跑起来。拆成表之后,
     * 每个 handler 都是普通实例方法,可以直接调用断言;表本身也能与
     * {@code SlashCommandParityTest} 的命令名集合对齐。
     *
     * <p><b>顺序敏感</b>:{@code List.of} 的次序就是原 if 链的判定次序(如 /models 先于 /model),
     * 不要为了"看起来整齐"而重排 —— 那会改变匹配结果。
     */
    private record SlashCommand(String name,
                                java.util.function.Predicate<String> match,
                                java.util.function.Predicate<String> handle) {
    }

    /**
     * 命令表(顺序即判定顺序,见 {@link SlashCommand} 的说明)。
     *
     * <p>每次调用新建:斜杠命令由用户手动触发、频率是"每轮最多一次",28 个短生命周期对象的
     * 开销可忽略;换成字段会引入初始化顺序与线程安全问题,不值。
     */
    private java.util.List<SlashCommand> slashCommands() {
        return java.util.List.of(
                new SlashCommand("/exit", t -> t.equals("/exit") || t.equals("/quit"), this::hExit),
                new SlashCommand("/diff", t -> t.equals("/diff") || t.startsWith("/diff "), this::hDiff),
                new SlashCommand("/usage", t -> t.equals("/usage"), this::hUsage),
                new SlashCommand("/history", t -> t.equals("/history"), this::hHistory),
                new SlashCommand("/mode", t -> t.equals("/mode") || t.startsWith("/mode "), this::hMode),
                new SlashCommand("/init", t -> t.equals("/init"), this::hInit),
                new SlashCommand("/doctor", t -> t.equals("/doctor") || t.startsWith("/doctor "), this::hDoctor),
                new SlashCommand("/help", t -> t.equals("/help"), this::hHelp),
                new SlashCommand("/compact", t -> t.equals("/compact") || t.startsWith("/compact "), this::hCompact),
                new SlashCommand("/theme", t -> t.equals("/theme") || t.startsWith("/theme "), this::hTheme),
                new SlashCommand("/models", t -> t.equals("/models") || t.startsWith("/models "), this::hModels),
                new SlashCommand("/goal", t -> t.equals("/goal") || t.startsWith("/goal "), this::hGoal),
                new SlashCommand("/model", t -> t.equals("/model") || t.startsWith("/model "), this::hModel),
                new SlashCommand("/plan", t -> t.equals("/plan"), this::hPlan),
                new SlashCommand("/clear", t -> t.equals("/clear"), this::hClear),
                new SlashCommand("/rewind", t -> t.equals("/rewind") || t.startsWith("/rewind "), this::hRewind),
                new SlashCommand("/restore", t -> t.equals("/restore") || t.startsWith("/restore "), this::hRestore),
                new SlashCommand("/todo", t -> t.equals("/todo"), this::hTodo),
                new SlashCommand("/effort", t -> t.equals("/effort") || t.startsWith("/effort "), this::hEffort),
                new SlashCommand("/tasks", t -> t.equals("/tasks") || t.startsWith("/tasks "), this::hTasks),
                new SlashCommand("/trust-hooks", t -> t.equals("/trust-hooks") || t.equals("/trust-hooks confirm"), this::hTrustHooks),
                new SlashCommand("/trust-mcp", t -> t.equals("/trust-mcp") || t.equals("/trust-mcp confirm"), this::hTrustMcp),
                new SlashCommand("/sessions", t -> t.equals("/sessions") || t.startsWith("/sessions "), this::hSessions),
                new SlashCommand("/cleanup", t -> t.equals("/cleanup") || t.startsWith("/cleanup "), this::hCleanup),
                new SlashCommand("/audit", t -> t.equals("/audit") || t.startsWith("/audit "), this::hAudit),
                new SlashCommand("/mcp", t -> t.equals("/mcp"), this::hMcp),
                new SlashCommand("/export", t -> t.equals("/export") || t.startsWith("/export "), this::hExport),
                new SlashCommand("/status", t -> t.equals("/status"), this::hStatus)
        );
    }

    /**
     * 斜杠命令分支:if (text.equals("/exit") || text.equals("/quit")) {
     */
    private boolean hExit(String text) {
        running.set(false);
        return true;
    }

    /**
     * 斜杠命令分支:if (text.equals("/diff") || text.startsWith("/diff ")) {
     */
    private boolean hDiff(String text) {
        // 会话变更预览(notes/384,阶段十一 G72):与 REPL 同一 ChangeDiff;
        // notice 是单行通道,故只给计数摘要(明细到 REPL /diff 看)
        // R517(整体审查):loop 在首个任务前为 null,此前直接 NPE 崩掉整个 TUI
        String arg = text.equals("/diff") ? "" : text.substring("/diff ".length()).strip();
        if (!arg.isEmpty()) {
            // TUI 没有多行 diff 面板;明确指路,避免“以为在看单文件 diff,实际只有总览”。
            state.notice = "(TUI 仅支持 /diff 会话总览;单文件明细请在 REPL 执行 /diff " + arg + ")";
        } else if (loop == null) {
            state.notice = "(尚无检查点 —— 先运行一个任务)";
        } else {
            state.notice = dev.jclaudecode.tool.ChangeDiff.summary(cwd, loop.checkpoints());
        }
        dirty.set(true);
        return true;
    }

    /**
     * 斜杠命令分支:if (text.equals("/usage")) {
     */
    private boolean hUsage(String text) {
        // 用量(notes/380 双端拉平):单行摘要,与 REPL /usage 同源(同一 UsageTracker)
        state.notice = loop == null ? "(尚无用量 —— 先运行一个任务)"
                : dev.jclaudecode.cli.Cli.usageNotice(loop.usageTracker());
        dirty.set(true);
        return true;
    }

    /**
     * 斜杠命令分支:if (text.equals("/history")) {
     */
    private boolean hHistory(String text) {
        // 输入历史(notes/380 双端拉平):REPL 一直是多行回看,TUI 只给单行摘要
        state.notice = dev.jclaudecode.cli.Cli.historyNotice(history);
        dirty.set(true);
        return true;
    }

    /**
     * 斜杠命令分支:if (text.equals("/mode") || text.startsWith("/mode ")) {
     */
    private boolean hMode(String text) {
        // 权限模式(notes/380 双端拉平):与 REPL 共用 applyMode,单一来源
        String arg = text.equals("/mode") ? null : text.substring("/mode ".length()).strip();
        state.notice = dev.jclaudecode.cli.Cli.applyMode(gate, arg);
        dirty.set(true);
        return true;
    }

    /**
     * 斜杠命令分支:if (text.equals("/init")) {
     */
    private boolean hInit(String text) {
        // 初始化脚手架(notes/380 双端拉平):复用 REPL 同一实现,输出收集成单行 notice
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        dev.jclaudecode.cli.Cli.handleInitCommand(cwd,
                new java.io.PrintStream(buf, true, java.nio.charset.StandardCharsets.UTF_8));
        String all = buf.toString(java.nio.charset.StandardCharsets.UTF_8).strip();
        state.notice = all.isEmpty()
                ? "[/init] 无输出"
                : "[" + all.replace("\n", "; ") + "]";
        dirty.set(true);
        return true;
    }

    /**
     * 斜杠命令分支:if (text.equals("/doctor") || text.startsWith("/doctor ")) {
     */
    private boolean hDoctor(String text) {
        // 环境自检(notes/381,阶段十一 G68):静态项即时出;`/doctor net` 要出网 →
        // 起后台线程(与 /models 同款),不阻塞渲染循环
        String sub = text.length() > "/doctor".length()
                ? text.substring("/doctor".length()).strip() : "";
        java.util.List<dev.jclaudecode.cli.Doctor.Item> items = dev.jclaudecode.cli.Cli.doctorItems(
                cwd, provider, dev.jclaudecode.cli.Cli.connectedMcpServers(tools));
        state.notice = dev.jclaudecode.cli.Cli.doctorNotice(items);
        dirty.set(true);
        if (sub.equals("net")) {
            Thread probe = new Thread(() -> {
                java.util.List<dev.jclaudecode.cli.Doctor.Item> all =
                        new java.util.ArrayList<>(items);
                all.add(dev.jclaudecode.cli.Doctor.connectivity(
                        dev.jclaudecode.cli.Cli.baseUrlForProvider(),
                        dev.jclaudecode.cli.Cli.apiKeyForProvider(),
                        dev.jclaudecode.cli.Cli.isAnthropicProvider()));
                synchronized (state) {
                    state.notice = dev.jclaudecode.cli.Cli.doctorNotice(all);
                }
                dirty.set(true);
            }, "jcc-tui-doctor");
            probe.setDaemon(true);
            probe.start();
        } else if (!sub.isEmpty()) {
            state.notice = "用法: /doctor(静态自检)/doctor net(追加端点连通性)";
        }
        return true;
    }

    /**
     * 斜杠命令分支:if (text.equals("/help")) {
     */
    private boolean hHelp(String text) {
        // R532(第 5 批):本 help 从单行 notice 改为消息区块,避免 520 显示列被 truncate 静默截断;
        // 命令名由 SlashCommands.ALL 生成,不再手工维护第二份清单。
        synchronized (state) {
            state.appendBlock(UiState.Block.of("帮助", Tui.GREEN, helpText()));
            state.notice = "";
        }
        dirty.set(true);
        return true;
    }

    /**
     * 斜杠命令分支:if (text.equals("/compact") || text.startsWith("/compact ")) {
     */
    private boolean hCompact(String text) {
        if (loop == null) {
            state.notice = "(尚无上下文可压缩 —— 先运行一个任务)";
            dirty.set(true);
            return true;
        }
        try {
            // 自定义指示(notes/383,阶段十一 G71):TUI 此前收了参数却丢弃,现与 REPL 同口径透传
            String compactHint = text.equals("/compact") ? null
                    : text.substring("/compact ".length()).strip();
            var stats = loop.fullCompactNow(compactHint);
            state.notice = stats == null ? "(无需压缩或压缩失败)"
                    : "(已压缩: " + stats.beforeTokens() + "→" + stats.afterTokens() + " token)";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            state.notice = "(压缩已中断)";
        } catch (RuntimeException e) {
            // 收窄兜底范围:原本的 catch (Exception) 会掩盖 NPE 这类编程错误
            // (字段 loop 未赋值时 /compact 必 NPE,却只提示 "(压缩出错 null)")。
            state.notice = "(压缩出错 " + e.getClass().getSimpleName() + ": " + e.getMessage() + ")";
        }
        refreshSessionStats(); // 压缩后消息/压缩计数/token 即时刷新
        dirty.set(true);
        return true;
    }

    /**
     * 斜杠命令分支:if (text.equals("/theme") || text.startsWith("/theme ")) {
     */
    private boolean hTheme(String text) {
        String arg = text.equals("/theme") ? null : text.substring("/theme ".length()).strip();
        Palette next = themeFor(arg);
        if (next != null) {
            palette = next;
            state.notice = "已切换为 " + themeName(next) + " 主题";
            // 主题持久化(notes/296 D1,round 360;notes/380 起实现迁到 Cli.persistTheme,
            // 与 REPL 的 /theme 共用同一份 read-modify-write,不再各写一套)
            if (dev.jclaudecode.cli.Cli.persistTheme(cwd, themeName(next))) {
                state.notice += "、已保存到 settings.json";
            } else {
                state.notice += "、保存失败(仅本进程有效)";
            }
        } else if (arg == null || arg.isEmpty()) {
            state.notice = "当前主题: " + themeName(palette) + "(/theme plain|default 切换)";
        } else {
            state.notice = "未知主题: " + arg + "(支持: plain | default)";
        }
        dirty.set(true);
        return true;
    }

    /**
     * 斜杠命令分支:if (text.equals("/models") || text.startsWith("/models ")) {
     */
    private boolean hModels(String text) {
        // 模型发现(notes/327,轮7;TUI 消化 notes/348,轮23):有参转 /model 复用切换链路;
        // 无参=后台线程拉取(notice 是单行通道,拉取结果以一行清单呈现),不阻塞渲染循环
        String arg = text.equals("/models") ? "" : text.substring("/models ".length()).strip();
        if (!arg.isEmpty()) {
            return slashCommand("/model " + arg);
        }
        state.notice = "(正在从端点拉取模型列表...)";
        dirty.set(true);
        Thread fetcher = new Thread(() -> {
            boolean anthropic = dev.jclaudecode.cli.Cli.isAnthropicProvider();
            String base = anthropic ? System.getenv("ANTHROPIC_BASE_URL") : System.getenv("OPENAI_BASE_URL");
            String key = anthropic ? System.getenv("ANTHROPIC_API_KEY") : System.getenv("OPENAI_API_KEY");
            try {
                java.util.List<String> ids = dev.jclaudecode.llm.ModelDiscovery.list(base, key, anthropic);
                synchronized (state) {
                    state.notice = modelsNotice(ids);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception e) {
                synchronized (state) {
                    state.notice = "[拉取失败] " + e.getMessage() + " — /model <名> 手工切换仍可用";
                }
            }
            dirty.set(true);
        }, "jcc-tui-models");
        fetcher.setDaemon(true);
        fetcher.start();
        return true;
    }

    /**
     * busy 期间仍可执行的 goal 控制命令(status/pause/stop 与无参用法查询)。
     *
     * <p>R534 复审 P1:这些命令只读写 {@code GoalState},不启动 runLoop;若跟着
     * 其余斜杠命令一起被 busy 分支拒绝,goal 运行期间就没有任何 UI 出口。
     * 用精确等值而非前缀: {@code /goal <新条件>} 是长驻任务,不能顺手放进来。
     *
     * @param text 已 strip 的输入行
     * @return true 表示是控制/用法命令
     */
    static boolean isGoalControlCommand(String text) {
        return text.equals("/goal") || text.equals("/goal status")
                || text.equals("/goal pause") || text.equals("/goal stop");
    }

    /** goal 子命令中只读写状态、不跑 runLoop 的那些(空串=用法查询)。 */
    private static boolean isGoalControlArg(String arg) {
        return arg.equals("status") || arg.equals("pause") || arg.equals("stop");
    }

    /**
     * 斜杠命令分支:if (text.equals("/goal") || text.startsWith("/goal ")) {
     */
    private boolean hGoal(String text) {
        // goal 持续执行(notes/328,轮8;TUI 消化 notes/348,轮23):与 REPL 同一 GoalRunner。
        // R534 复审 P1:goal 由后台线程跑 runLoop 时 state.busy 恒为真 —— 原先的
        // "busy 一律拒绝"把 /goal status|pause|stop 也挡在外面,而 ESC 只取消当前轮
        // (runLoop 会立刻进下一轮),用户除了等满迭代上限别无他法。控制命令只读写
        // 目标状态、不跑 runLoop,必须放行;开新目标/resume 仍等当前任务结束。
        dev.jclaudecode.cli.GoalRunner runner = ensureGoalRunner();
        String arg = text.equals("/goal") ? "" : text.substring("/goal ".length()).strip();
        // 只有真正会跑 runLoop 的输入才后台化:新目标 / 有目标时的 resume。
        // 空参是用法查询;status/pause/stop 是同步快路径;无目标 resume 只输出“无可恢复”。
        boolean controlOnly = arg.isEmpty() || isGoalControlArg(arg);
        if (state.busy && !controlOnly) {
            state.notice = "(任务运行中,仅 /goal status|pause|stop 可用;结束后再开新目标)";
            dirty.set(true);
            return true;
        }
        boolean resumeWithoutTarget = arg.equals("resume") && !runner.active();
        boolean runsLoop = !arg.isEmpty() && !controlOnly && !resumeWithoutTarget;
        if (runsLoop) {
            // 开新目标或 resume:runLoop 同步长驻,后台线程驱动
            synchronized (state) {
                state.busy = true;
            }
            dirty.set(true);
            Thread driver = new Thread(() -> {
                try {
                    runner.handle(text);
                } finally {
                    if (goalDriver == Thread.currentThread()) {
                        goalDriver = null;
                    }
                    synchronized (state) {
                        state.busy = false;
                        // 进度段同步(notes/351,轮26):终态时 progressTag 为空 → 状态栏清位
                        state.goalStatus = runner.progressTag();
                    }
                    dirty.set(true);
                }
            }, "jcc-tui-goal");
            goalDriver = driver;
            driver.setDaemon(true);
            driver.start();
        } else {
            runner.handle(text);
            // R534:stop 时驱动线程可能正卡在一轮里。runner.handle 只置 goal=null,
            // runLoop 要等这一轮自然跑完才看得到;补一次取消,让当前轮立刻收口。
            if ("stop".equals(arg) && goalDriver != null && goalDriver.isAlive() && loop != null) {
                loop.cancelCurrentTurn();
            }
            // 快路径(status/pause/stop)同步(notes/351,轮26):pause/stop 后状态栏即时反映
            synchronized (state) {
                state.goalStatus = runner.progressTag();
            }
        }
        dirty.set(true);
        return true;
    }

    /**
     * 斜杠命令分支:if (text.equals("/model") || text.startsWith("/model ")) {
     */
    private boolean hModel(String text) {
        String name = text.equals("/model") ? null : text.substring("/model ".length()).strip();
        if (name == null || name.isEmpty()) {
            state.notice = "当前模型: " + provider.info().displayName() + "(/model <name> 切换)";
        } else {
            try {
                // 批次 7 附录 A 发现 2:与 REPL 共用同一个可注入出口,消除双端漂移。
                // 此前硬编码 Providers.fromEnv,导致 TUI 的 /model 重建路径在测试里
                // 无法被假 provider 驱动(无密钥必抛),Fullscreen 端因此长期零覆盖。
                ChatProvider next = dev.jclaudecode.cli.Cli.providerForRun(name);
                // 先构建成功再发布字段:newLoop 若抛异常,不留“provider 已换、loop 仍旧”的半状态。
                AgentLoop nextLoop = newLoop(next);
                // R532(第 5 批):此前 provider 字段是 final,只换了 loop/state.model,
                // 导致 /model 无参、/status、TaskTool 仍看旧 provider。这里一并更新,
                // 并复用 REPL 的 meta 写入与 TaskTool 重绑,避免子代理继续用旧模型。
                provider = next;
                loop = nextLoop;
                state.model = next.info().model();
                // 内存态先全部收敛(provider/loop/TaskTool/goalRunner),即使 meta 落盘失败,
                // 当前会话也不会出现“界面新模型、子代理旧模型”的半切换状态。
                // 批次 7 §2.13:/model 重建复用同一会话级 Hooks,SubAgents 不再重新 load
                dev.jclaudecode.cli.Cli.registerTaskTool(tools, gate, cwd, provider, sessionHooks);
                boolean goalDropped = onModelSwitched(); // notes/350(轮25):goalRunner 持旧模型 loop,置空待重建
                try {
                    session.writeMeta(dev.jclaudecode.cli.Cli.metaFor(provider, session));
                    state.notice = "已切换模型: " + next.info().displayName();
                } catch (java.io.IOException e) {
                    state.notice = "已切换模型,但保存会话元数据失败: " + e.getMessage();
                }
                if (goalDropped) {
                    // runner 的 loop 属于旧模型,无法安全迁移;明确告知用户,并清掉状态栏
                    // 残留的 goal 进度段,避免“界面还在跑 goal、实际 runner 已被丢弃”。
                    synchronized (state) {
                        state.goalStatus = "";
                    }
                    state.notice += "。原 goal 已停止,需重新 /goal";
                }
            } catch (RuntimeException e) {
                state.notice = "切换失败: " + e.getMessage();
            }
        }
        dirty.set(true);
        return true;
    }

    /**
     * 斜杠命令分支:if (text.equals("/plan")) {
     */
    private boolean hPlan(String text) {
        // plan 模式切换(round 267):单一来源 planToggle——REPL /plan(round 275 起)也委托本方法;
        // ADR-003 D6 bypass 互斥(拒绝时不动 gate)
        boolean now = !gate.isPlanMode();
        state.notice = planToggle(gate, now);
        dirty.set(true);
        return true;
    }

    /**
     * 斜杠命令分支:if (text.equals("/clear")) {
     */
    private boolean hClear(String text) {
        // /clear(notes/304 D3,round 368):清空会话上下文(plan 模式允许——plan 只约束工具,不约束会话管理)
        try {
            session.reset();
            state.notice = "会话已清空(上下文与转写文件已重置)";
        } catch (IOException e) {
            state.notice = "清空失败: " + e.getMessage();
        }
        refreshSessionStats();
        dirty.set(true);
        return true;
    }

    /**
     * 斜杠命令分支:if (text.equals("/rewind") || text.startsWith("/rewind ")) {
     */
    private boolean hRewind(String text) {
        // /rewind(notes/322,round 382):回退最近 N 轮用户输入及其全部产物(plan 模式允许,同 /clear)
        String arg = text.equals("/rewind") ? "" : text.substring("/rewind ".length()).strip();
        int turns;
        try {
            turns = arg.isEmpty() ? 1 : Integer.parseInt(arg);
        } catch (NumberFormatException e) {
            state.notice = "用法: /rewind [N](N 为要回退的用户输入轮数,默认 1)";
            dirty.set(true);
            return true;
        }
        if (turns <= 0) {
            state.notice = "N 必须为正整数";
            dirty.set(true);
            return true;
        }
        try {
            int removed = session.rewindTurns(turns);
            state.notice = removed == 0 ? "(无可回退的轮次)"
                    : "(已回退 " + turns + " 轮,删除 " + removed + " 条消息)";
        } catch (IOException e) {
            state.notice = "回退失败: " + e.getMessage();
        }
        refreshSessionStats();
        dirty.set(true);
        return true;
    }

    /**
     * 斜杠命令分支:if (text.equals("/restore") || text.startsWith("/restore ")) {
     */
    private boolean hRestore(String text) {
        // /restore(notes/367,阶段十 G56):文件检查点回滚,与 /rewind 正交(会话 vs 文件);
        // notice 是单行通道:清单只给首行+计数,恢复结果压成一行(换行→分号)
        // R531(第 4 批复审 P1):无参分支有 loop 守卫,带参分支此前仍会 NPE
        // (首个任务前输入 /restore 1 → NPE 逃出 handle → 回退区块模式)。
        if (loop == null) {
            state.notice = "(尚无检查点 —— 先运行一个任务)";
            dirty.set(true);
            return true;
        }
        String arg = text.equals("/restore") ? "" : text.substring("/restore ".length()).strip();
        if (arg.isEmpty()) {
            String listing = loop.checkpoints().list();
            String[] lines = listing.split("\n");
            // 每个检查点首行形如 "  #12  Edit ...";此前用 lines.length-2 会把文件路径行
            // 也算成检查点。按行首编号计数,与 Checkpoints.list 的结构同源。
            long count = java.util.Arrays.stream(lines)
                    .filter(l -> l.stripLeading().startsWith("#"))
                    .count();
            state.notice = lines.length == 1
                    ? listing
                    : lines[0] + "(共 " + count + " 项;恢复: /restore <编号>)";
            dirty.set(true);
            return true;
        }
        try {
            int seq = Integer.parseInt(arg);
            state.notice = loop.checkpoints().restore(seq).replace("\n", "; ");
        } catch (NumberFormatException e) {
            state.notice = "用法: /restore(列出检查点)或 /restore <编号>";
        } catch (IllegalArgumentException | dev.jclaudecode.tool.ToolException
                | java.io.IOException e) {
            state.notice = "恢复失败: " + e.getMessage();
        }
        dirty.set(true);
        return true;
    }

    /**
     * 斜杠命令分支:if (text.equals("/todo")) {
     */
    private boolean hTodo(String text) {
        // /todo(notes/372,阶段十 G58):单行清单(≤3 条全显,更多给计数)
        state.notice = todoNotice(new dev.jclaudecode.tool.TodoStore(cwd));
        dirty.set(true);
        return true;
    }

    /**
     * 斜杠命令分支:if (text.equals("/effort") || text.startsWith("/effort ")) {
     */
    private boolean hEffort(String text) {
        // /effort(notes/376,阶段十 G62):会话内调推理强度;REPL 与 TUI 同一 effortLine
        String arg = text.equals("/effort") ? "" : text.substring("/effort ".length()).strip();
        state.notice = dev.jclaudecode.cli.Cli.effortLine(arg,
                dev.jclaudecode.cli.Cli::modelSupportsEffort, provider.info().model());
        dirty.set(true);
        return true;
    }

    /**
     * 斜杠命令分支:if (text.equals("/tasks") || text.startsWith("/tasks kill")) {
     */
    private boolean hTasks(String text) {
        // R462:kill <n> 终止后台任务;无参=列表(既有)
        if (text.startsWith("/tasks kill")) {
            String num = text.substring("/tasks kill".length()).strip();
            try {
                state.notice = new dev.jclaudecode.tool.BackgroundTasks(cwd)
                        .kill(Integer.parseInt(num));
            } catch (NumberFormatException e) {
                state.notice = "[/tasks] 用法: /tasks kill <编号>";
            }
            dirty.set(true);
            return true;
        }
        // /tasks(notes/374,阶段十 G59):后台任务首行 + 运行中数量
        String listing = new dev.jclaudecode.tool.BackgroundTasks(cwd).list();
        String[] lines = listing.split("\n");
        long running = java.util.Arrays.stream(lines).filter(l -> l.contains("[运行中]")).count();
        state.notice = lines.length == 1 ? listing
                : lines[0] + "(运行中 " + running + ";详情: Read 任务日志,终止: /tasks kill <编号>)";
        dirty.set(true);
        return true;
    }

    /**
     * 斜杠命令分支:if (text.equals("/trust-hooks") || text.equals("/trust-hooks confirm")) {
     */
    private boolean hTrustHooks(String text) {
        // R488:授权项目层 hooks(两步制:先预览原文不落账,confirm 才写台账);
        // notice 是单行通道,多行结果只留首行。
        // R531(第 4 批复审 P2):TUI 看不到完整原文,拒绝直接 confirm —— 两步制不能退化成盲授权。
        if (text.endsWith("confirm")) {
            state.notice = "TUI 不展示授权原文,未执行 confirm;请到 REPL 执行 /trust-hooks confirm";
            dirty.set(true);
            return true;
        }
        String result = dev.jclaudecode.cli.Cli.handleTrustHooks(cwd);
        String[] lines = result.split("\n");
        state.notice = lines.length <= 1 ? result
                : lines[0].strip() + "(hooks 原文见 REPL 的 /trust-hooks 输出)";
        dirty.set(true);
        return true;
    }

    /**
     * 斜杠命令分支:if (text.equals("/trust-mcp") || text.equals("/trust-mcp confirm")) {
     */
    private boolean hTrustMcp(String text) {
        // R489:与 /trust-hooks 同款两步制——notice 是单行通道,多行结果只留首行。
        // R531(第 4 批复审 P2):与 hooks 同口径,TUI 拒绝盲 confirm。
        if (text.endsWith("confirm")) {
            state.notice = "TUI 不展示授权原文,未执行 confirm;请到 REPL 执行 /trust-mcp confirm";
            dirty.set(true);
            return true;
        }
        String result = dev.jclaudecode.cli.Cli.handleTrustMcp(cwd);
        String[] lines = result.split("\n");
        state.notice = lines.length <= 1 ? result
                : lines[0].strip() + "(MCP 原文见 REPL 的 /trust-mcp 输出)";
        dirty.set(true);
        return true;
    }

    /**
     * 斜杠命令分支:if (text.equals("/sessions") || text.startsWith("/sessions ")) {
     */
    private boolean hSessions(String text) {
        // R460/461:会话管理;notice 是单行通道,多行结果压成首行+条数(rename/rm/find 是单行反馈,完整显示)
        String result = dev.jclaudecode.cli.Cli.handleSessions(cwd,
                text.equals("/sessions") ? "" : text.substring("/sessions ".length()));
        String[] lines = result.split("\n");
        if (lines.length <= 1) {
            state.notice = result;
        } else {
            // 展示首条会话摘要(含 id 前缀),否则 TUI 用户看不到 id,rename/rm 无法操作。
            state.notice = lines[0].strip() + " 首条: " + shortText(lines[1].strip())
                    + "(完整列表见 REPL /sessions)";
        }
        dirty.set(true);
        return true;
    }

    /**
     * 斜杠命令分支:if (text.equals("/cleanup") || text.startsWith("/cleanup ")) {
     */
    private boolean hCleanup(String text) {
        // R493:会话目录垃圾清理;多行报告压成首行(apply 的单行结论也会完整显示)
        String result = dev.jclaudecode.cli.Cli.handleCleanup(
                text.equals("/cleanup") ? "" : text.substring("/cleanup ".length()));
        String[] lines = result.split("\n");
        if (lines.length <= 1) {
            state.notice = result;
        } else {
            String first = lines[0].strip();
            String next = lines[1].strip();
            // 只有“只读报告且有可清理项”才提示 apply;无需清理/apply 成功后不再自指。
            String hint = next.startsWith("(只读报告") ? "(确认后执行 /cleanup apply)" : "";
            state.notice = first + hint;
        }
        dirty.set(true);
        return true;
    }

    /**
     * 斜杠命令分支:if (text.equals("/audit") || text.startsWith("/audit ")) {
     */
    private boolean hAudit(String text) {
        // R506:权限审计查看;多行结果压成首行(计数行),全文见 REPL 的 /audit
        String result = dev.jclaudecode.cli.Cli.handleAudit(
                text.equals("/audit") ? "" : text.substring("/audit ".length()));
        String[] lines = result.split("\n");
        state.notice = lines.length <= 1 ? result : lines[0].strip() + "(全文见 REPL /audit)";
        dirty.set(true);
        return true;
    }

    /**
     * 斜杠命令分支:if (text.equals("/mcp")) {
     */
    private boolean hMcp(String text) {
        // R514:MCP 连接面板 —— TUI 不持有连接句柄,降级为注册表归组
        // (连接状态/延迟/最近错误见 REPL 的 /mcp)。
        // R517(整体审查):loop 首个任务前为 null,此前直接 NPE 崩掉整个 TUI
        String result = loop == null
                ? "[/mcp] 未连接任何 MCP server(尚无注册表 —— 先运行一个任务)。"
                : dev.jclaudecode.cli.Cli.handleMcpPanel(loop.registry(), null);
        String[] lines = result.split("\n");
        state.notice = lines.length <= 1 ? result : lines[0].strip() + "(详情见 REPL /mcp)";
        dirty.set(true);
        return true;
    }

    /**
     * 斜杠命令分支:if (text.equals("/export") || text.startsWith("/export ")) {
     */
    private boolean hExport(String text) {
        // /export(notes/373,阶段十 G61):默认名导出,notice 报路径
        String arg = text.equals("/export") ? "" : text.substring("/export ".length()).strip();
        try {
            Path exported = dev.jclaudecode.cli.Cli.exportMarkdown(
                    session, cwd, arg.isEmpty() ? null : arg);
            state.notice = "已导出: " + exported;
        } catch (java.io.IOException e) {
            state.notice = "导出失败: " + e.getMessage();
        }
        dirty.set(true);
        return true;
    }

    /**
     * 斜杠命令分支:if (text.equals("/status")) {
     */
    private boolean hStatus(String text) {
        // 状态一览(notes/200 D1/D2,round 263):与 CLI /status 共用 statusLines 单一口径;
        // notice 是单行提示 → 逐行以 " ; " 连接;主题取运行期 palette(比 env 准);
        // planFeatures=true(TUI 无该开关,plan 模式由 gate.isPlanMode() 直接反映)
        state.notice = statusNotice(provider, session, gate, palette);
        dirty.set(true);
        return true;
    }


    /**
     * /models 的 notice 文本(notes/348,轮23):拉取结果压成单行清单(notice 是单行通道);
     * 包私有纯函数,便于测试。
     */
    static String modelsNotice(java.util.List<String> ids) {
        if (ids.isEmpty()) {
            return "(端点未返回任何模型)";
        }
        return "可用模型(" + ids.size() + "): " + String.join(", ", ids) + " — /models <名> 切换";
    }

    /**
     * /todo 的 notice 文本(notes/372,阶段十 G58):notice 是单行通道——
     * ≤3 条逐条压缩显示,更多给计数;空清单给指引。
     */
    static String todoNotice(dev.jclaudecode.tool.TodoStore store) {
        java.util.List<dev.jclaudecode.tool.TodoStore.Todo> todos;
        try {
            todos = store.list();
        } catch (java.io.IOException e) {
            return "任务清单读取失败: " + e.getMessage();
        }
        if (todos.isEmpty()) {
            return "(任务清单为空;模型可用 Todo 工具拆条目)";
        }
        StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (var t : todos) {
            if (shown == 3) {
                sb.append(" …(共 ").append(todos.size()).append(" 项)");
                break;
            }
            if (shown > 0) {
                sb.append("; ");
            }
            sb.append("#").append(t.id());
            sb.append(switch (t.status()) {
                case PENDING -> "[ ] ";
                case IN_PROGRESS -> "[~] ";
                case COMPLETED -> "[x] ";
            }).append(shortText(t.text()));
            shown++;
        }
        if (todos.size() <= 3) {
            long done = todos.stream()
                    .filter(t -> t.status() == dev.jclaudecode.tool.TodoStore.Status.COMPLETED).count();
            sb.append(" (").append(done).append('/').append(todos.size()).append(" 完成)");
        }
        return sb.toString();
    }

    private static String shortText(String text) {
        String line = text.replace("\n", " ").strip();
        return line.length() > 40 ? dev.jclaudecode.tool.TruncateService.safeCut(line, 40) + "…" : line;
    }

    /** 惰性创建的 GoalRunner(notes/348,轮23):/goal 接线;REPL 与 TUI 同一实现。 */
    private dev.jclaudecode.cli.GoalRunner goalRunner;

    /**
     * 正在跑 runLoop 的驱动线程(R534):/goal stop 据此判断"当前轮是否需要取消"。
     * volatile:TUI 输入线程读、驱动线程在 finally 里清。
     */
    private volatile Thread goalDriver;

    /**
     * 惰性创建 GoalRunner(notes/348,轮23):与 REPL 同口径(JCC_GOAL_VALIDATE_CMD 决定验证器)。
     * <p>notes/350(轮25 修复):loop 字段仅在实际跑任务/模型切换时赋值,首个任务前为 null——
     * 此前直接捕获会 NPE;现在 null 时现建 goal 专用 loop。/model 切换经
     * {@link #onModelSwitched()} 同步重建,保证 goal 跟随当前模型。</p>
     */
    private dev.jclaudecode.cli.GoalRunner ensureGoalRunner() {
        if (goalRunner == null) {
            String validateCmd = System.getenv("JCC_GOAL_VALIDATE_CMD");
            AgentLoop goalLoop = loop != null ? loop : newLoop(provider);
            // 首个任务前直接 /goal 时,把 goal 专用 loop 发布到字段,
            // 否则 busy 期间的 steer 分支拿不到 AgentLoop,插话会静默失败。
            loop = goalLoop;
            goalRunner = new dev.jclaudecode.cli.GoalRunner(goalLoop, tools,
                    validateCmd != null && !validateCmd.isBlank()
                            ? new dev.jclaudecode.tool.TestsPassValidator(validateCmd, cwd)
                            : dev.jclaudecode.tool.GoalValidator.noop(),
                    this::appendGoalLine);
        }
        return goalRunner;
    }

    /**
     * goal 输出通道(notes/350,轮25 修复):此前复用 appendAssistant,但 currentAssistant
     * 仅在 startWorker 时设置,goal 从不创建 block → 输出被静默丢弃。改为独立落块,
     * 不依赖 worker 生命周期。notes/351(轮26):同步刷新状态栏常驻进度段。
     */
    private void appendGoalLine(String text) {
        synchronized (state) {
            // R544(P1-3 同口径)：goal 输出不经过 appendAssistant，入口同样得净化
            state.appendBlock(UiState.Block.of("goal", Tui.GREEN, Tui.stripAnsi(text)));
            state.goalStatus = goalRunner == null ? "" : goalRunner.progressTag();
        }
        dirty.set(true);
    }

    /**
     * 主线程同步会话统计:clear/rewind/compact 会改变消息数/压缩数,不能等下一轮 worker 结束。
     * 与 worker 结束块同一数据源(Session + TokenEstimator),避免状态栏长期显示旧值。
     */
    private void refreshSessionStats() {
        synchronized (state) {
            state.messageCount = session.messages().size();
            state.compactionCount = session.compactions().size();
            state.tokenStatus = dev.jclaudecode.loop.TokenEstimator.statusText(
                    session.messages(), 200_000);
        }
        dirty.set(true);
    }

    /**
     * /model 切换后的同步点(notes/350,轮25):goalRunner 持旧模型 loop,置空待下次 /goal 重建。
     *
     * <p>丢弃 runner 必须同时摘掉它注册的 {@code GoalTool}:否则注册表里仍留着一个
     * 绑定旧 {@code GoalState} 的工具,下一轮模型还能调用到已废弃的目标(R532 复审)。
     *
     * @return {@code true} 表示丢弃了一个仍在推进(PAUSED/BLOCKED 也算)的目标
     */
    private boolean onModelSwitched() {
        if (goalRunner == null) {
            return false;
        }
        boolean active = goalRunner.active();
        tools.unregister("goal");
        goalRunner = null; // 下次 /goal 重新 ensure(取新 loop)
        return active;
    }

    /**
     * /status 的 notice 文本组装(notes/203 G26,round 266):包私有纯函数,
     * 让 Fullscreen 分支(构造需终端、原不可测)的可测部分收敛到此处。
     *
     * @return 各状态行以 "  ;  " 连接的单行提示
     */
    static String statusNotice(ChatProvider provider, Session session,
                               dev.jclaudecode.tool.PermissionGate gate, Palette palette) {
        return String.join("  ;  ",
                dev.jclaudecode.cli.Cli.statusLines(provider, session, gate, true, themeName(palette)));
    }

    /**
     * /help 的文本(R532 第 5 批):多行命令索引,由消息区块渲染。
     * 命令名由 {@code SlashCommands.ALL} 生成,避免手工清单漏命令与单行 notice 截断。
     * 包私有纯函数,便于测试(与 statusNotice/planToggle 同款)。
     *
     * @return 含全部命令名(含别名)与操作提示的多行文本
     */
    static String helpText() {
        StringBuilder sb = new StringBuilder("命令索引(详情见 README 命令表):");
        for (dev.jclaudecode.cli.SlashCommands.Entry e : dev.jclaudecode.cli.SlashCommands.ALL) {
            sb.append("\n  ").append(e.name());
            if (!e.aliases().isEmpty()) {
                sb.append(" (别名: ").append(String.join(", ", e.aliases())).append(")");
            }
        }
        sb.append("\nESC: 运行中取消当前轮;运行中直接输入文本即插话");
        sb.append("\n运行中仍可用: /goal status|pause|stop");
        return sb.toString();
    }

    /**
     * 会话分段提示(notes/263 G49,round 327):超 {@code maxLines} 时返回建议 /compact 的
     * 单行提示,与 REPL(Cli L558-562)同口径;未超限或 {@code maxLines <= 0}(禁用,与 REPL
     * 同语义)返回 null。包私有纯函数,便于测试。
     *
     * @param lineCount 当前会话记录数(messages + compactions)
     * @param maxLines  阈值(JCC_SESSION_MAX_LINES,默认 500;<=0 禁用)
     * @return 提示文案,或 null(不提示)
     */
    static String segmentHint(long lineCount, long maxLines) {
        if (maxLines <= 0 || lineCount <= maxLines) {
            return null;
        }
        return "(会话已达 " + lineCount + " 条记录(阈值 " + maxLines + "),建议 /compact 压缩上下文)";
    }

    /**
     * 主题显示名(notes/203 G27,round 266):toolColor 为空即 plain 主题,否则 default。
     * 收敛 /theme 两处与 /status 一处共三处内联三元;包私有纯函数,便于测试。
     *
     * @param palette 当前主题(非 null)
     * @return "plain" 或 "default"
     */
    public static String themeName(Palette palette) {
        return palette.toolColor().isEmpty() ? "plain" : "default";
    }

    /**
     * /plan 切换语义(notes/204,round 267):规划(只读)↔ 执行——bypass 下拒绝开启 plan
     * (互斥,ADR-003 D6);否则切换 gate 并返回提示文案。纯函数,便于测试。
     * round 275(notes/211 G29)起 public:CLI REPL /plan 也委托本方法,单一来源
     * (PlanToggleTest 4 例守护同时覆盖两条路径,notes/231)。
     *
     * @param gate 权限门(会被切换)
     * @param now  目标状态(true=开 plan)
     * @return notice 文案(永不为 null);拒绝时返回提示且不切 gate
     */
    public static String planToggle(dev.jclaudecode.tool.PermissionGate gate, boolean now) {
        if (now && gate.isBypassAll()) {
            return "[--dangerously-skip-permissions 下不可用 plan 模式]";
        }
        gate.setPlanMode(now);
        return now ? "[plan 模式开:只读探索,不会修改文件]"
                : "[plan 模式关:可正常执行写操作]";
    }

    /**
     * /theme 参数解析(notes/46 D1/D2,包私有便于测试):
     * plain/default(忽略大小写)→ 对应主题;null/空白/未知 → null(不切换)。
     *
     * @param arg /theme 后的参数;null 表示无参
     * @return 新主题;无参或未知值返回 null
     */
    static Palette themeFor(String arg) {
        if (arg == null || arg.isBlank()) {
            return null;
        }
        if ("plain".equalsIgnoreCase(arg)) {
            return Palette.plain();
        }
        if ("default".equalsIgnoreCase(arg)) {
            return Palette.defaults();
        }
        return null;
    }

    /**
     * 起 worker 线程跑一轮 AgentLoop,并把用户提问与助手区块先落到 {@link UiState}。
     *
     * @param text 用户任务文本(非空)
     */
    private void startWorker(String text, java.util.List<dev.jclaudecode.model.ContentBlock.Image> images) {
        synchronized (state) {
            state.busy = true;
            state.appendBlock(UiState.Block.of("你", Tui.CYAN, text));
            UiState.Block asst = new UiState.Block("jClaudeCode", Tui.MAGENTA);
            state.appendBlock(asst);
            currentAssistant.set(asst);
        }
        dirty.set(true);
        ToolObserver observer = new ToolObserver() {
            @Override
            public void onToolStart(String toolName, com.fasterxml.jackson.databind.JsonNode input) {
                appendAssistant("⚙ " + toolName);
                state.addToolEvent("⚙ " + toolName);
            }

            @Override
            public void onToolEnd(String toolName, String toolUseId, boolean success, String resultPreview) {
                appendAssistant("✔ " + toolName + (success ? " 完成" : " 失败") + " — " + Tui.stripAnsi(resultPreview));
                state.addToolEvent("✔ " + toolName + (success ? " 完成" : " 失败") + " — " + Tui.stripAnsi(resultPreview));
            }

            @Override
            public void onCompaction(String summaryPreview, int preservedMessages) {
                appendAssistant("♻ 上下文压缩: 保留最近 " + preservedMessages + " 条,摘要: " + Tui.stripAnsi(summaryPreview));
            }
        };
        AgentLoop currentLoop = newLoop(provider, observer);
        // 必须发布到字段:斜杠命令 /compact 依赖 this.loop,此前只有 /model 分支赋值,
        // 导致 /compact 必然 NPE 并被下面的宽 catch 吞成 "(压缩出错 null)"
        // (审查 round 28 修复)。
        this.loop = currentLoop;
        worker = new Thread(() -> {
            AgentLoop.TurnResult result;
            try {
                result = currentLoop.runOnce(text, images, new ChatProvider.Listener() {
                    @Override
                    public void onTextDelta(String text) {
                        appendAssistant(text);
                    }

                    @Override
                    public void onOutputUsage(int outputTokens) {
                        // R466:流式过程中实时显示输出 token(轮末被 result.tokenStatus 覆盖)
                        synchronized (state) {
                            state.tokenStatus = "输出中 · 已生成约 " + outputTokens + " tokens";
                        }
                        dirty.set(true);
                    }
                });
                // R463:轮末后台任务完成通知(与 REPL 同口径;.notified 标记防重复)
                try {
                    String notice = new dev.jclaudecode.tool.BackgroundTasks(cwd).finishedNotice();
                    if (notice != null) {
                        appendAssistant("\n[后台] " + notice.replace("\n", "\n[后台] "));
                    }
                } catch (Exception ignored) {
                    // 通知失败不影响主流程
                }
                synchronized (state) {
                    state.tokenStatus = result.tokenStatus();
                    // 会话统计(notes/55 D1):每轮结束后从 Session 同步消息数与压缩次数
                    state.messageCount = session.messages().size();
                    state.compactionCount = session.compactions().size();
                    // 工具耗时接线(notes/54 D3):AgentLoop 里算完即弃的 lastToolDurationMs
                    // 必须在这里同步进状态,状态栏的 [tool:Nms] 才有数据来源,否则是死字段
                    state.toolDurationMs = currentLoop.lastToolDurationMs();
                }
            } catch (InterruptedException e) {
                appendAssistant("(已中断)");
            } catch (Exception e) {
                appendAssistant("[出错] " + e.getMessage());
            } finally {
                synchronized (state) {
                    state.busy = false;
                }
                dirty.set(true);
            }
        });
        worker.start();
    }

    /**
     * 把一段助手输出(流式增量或工具事件)追加到当前助手区块。
     *
     * <p>由 worker 线程调用,因此块内容写入与 {@code state.busy} 的清除都在
     * {@code synchronized (state)} 下;渲染侧同样持 {@code state} 锁读取,保证可见性。
     *
     * @param text 增量文本;当前无助手区块(如压缩提示发生在轮次之外)时静默丢弃
     */
    private void appendAssistant(String text) {
        UiState.Block block = currentAssistant.get();
        if (block == null) {
            return;
        }
        synchronized (state) {
            // R544(P1-3)：入口统一去 ANSI —— REPL 侧每个模型/工具文本出口都过 Tui.stripAnsi
            // （Cli:1472/1621/1632/1743…），而 TUI 侧只有工具结果行过了，正文/压缩摘要直接落屏。
            // Layout.truncate 对除 \t 外的 C0 一律丢弃、却把 ESC 当“已有转义序列”整段保留，
            // 于是仓库内容/MCP 返回被模型复述后，`ESC[2J`（整屏被清而差分基准还在）、
            // `ESC]0;`（改窗口标题）、`ESC]52;`（**写用户剪贴板**）会真正发到终端。
            block.append(Tui.stripAnsi(text));
        }
        dirty.set(true);
    }

    /**
     * 构建一个不挂 ToolObserver 的 AgentLoop(斜杠命令切换模型后重建用)。
     *
     * @param p provider
     * @return 新的 AgentLoop
     */
    private AgentLoop newLoop(ChatProvider p) {
        // 批次 7 §2.13:复用会话级实例(11 参注入构造,不 load);sessionStart 实例级幂等,
        // /model 重建 / 多次输入重建 loop 都只算一次触发
        sessionHooks.sessionStart("tui");
        return new AgentLoop(p, tools, gate,
                bypass ? Approver.alwaysAllow() : approver(),
                session, cwd, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS, ToolObserver.noop(),
                sessionHooks);
    }

    /**
     * 构建一个带 ToolObserver 的 AgentLoop(实际跑任务用)。
     *
     * @param p        provider
     * @param observer 工具事件回调(会在 worker 线程被调用,写 {@link UiState})
     * @return 新的 AgentLoop
     */
    private AgentLoop newLoop(ChatProvider p, ToolObserver observer) {
        // 批次 7 §2.13:同上,复用会话级实例,不重复 load / fire
        sessionHooks.sessionStart("tui");
        return new AgentLoop(p, tools, gate,
                bypass ? Approver.alwaysAllow() : approver(),
                session, cwd, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS, observer,
                sessionHooks);
    }

    /**
     * 构造权限确认器。
     *
     * @return bypass 时为全放行;否则返回"把询问转交给主线程"的协作式 approver
     */
    private Approver approver() {
        if (bypass) {
            return Approver.alwaysAllow();
        }
        // 全屏:权限一律询问并输入 y/n/s/p(复用 Cli 的交互式 approver 风格)
        return new Approver() {
            @Override
            public boolean confirm(dev.jclaudecode.tool.ToolSpec spec, com.fasterxml.jackson.databind.JsonNode input) {
                return choose(spec, input) != Approver.PermissionChoice.DENY;
            }

            @Override
            public Approver.PermissionChoice choose(dev.jclaudecode.tool.ToolSpec spec, com.fasterxml.jackson.databind.JsonNode input) {
                // SP2b 协作式:提交请求,主线程渲染提示并读键应答(避免线程竞争读 reader)
                PermRequest request = new PermRequest(spec);
                permRequest = request;
                dirty.set(true);
                try {
                    synchronized (request) {
                        while (!request.answered) {
                            request.wait();
                        }
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return Approver.PermissionChoice.DENY;
                } finally {
                    // R540:只清**自己**那个请求。无条件清空会把下一个请求一并抹掉 ——
                    // 本 worker 从被唤醒到 finally 之间,模型可能已经在下一个工具上
                    // 提交了新请求(permRequest 已指向它),此时清空会让新 worker 永久 wait。
                    if (permRequest == request) {
                        permRequest = null;
                    }
                }
                return request.result;
            }
        };
    }

    /**
     * 测试缝隙(P0-1 闭环):把按键交给真实的 {@link #handle(Keys.Key)},与 {@code loop()} 内
     * 调用的是同一个方法。
     *
     * <p>为什么需要:验证 R540 的 ESC/CTRL_C 修复时,"键被交回"只是前半程 —— 还得证明交回后
     * 生产走的是 {@code busy == true} 的"取消当前轮"分支,而不是 {@code !busy} 的"退出应用"分支。
     * 只读源码得出的结论没有断言背书,故开此缝隙。
     *
     * <p>与 {@link #stateForTest()} 同款:只改可见性,不改变任何行为。
     *
     * @param key 已解析的逻辑键(调用方保证非 null)
     */
    void handleForTest(Keys.Key key) {
        handle(key);
    }

    /**
     * 主线程应答权限询问;返回 true 表示已消费该键。
     *
     * <p>非字符键也被视为一次应答:此时结果取默认的 {@code DENY}——
     * 宁可拒绝也不让 worker 卡死在 {@code wait()} 上。
     *
     * <p><b>ESC / CTRL_C 是例外(R540)</b>:它们是文档化的"退出/取消"键
     * ({@code handle()} 里 ESC=停本轮、CTRL_C=停程序),不能被权限提示吞掉 ——
     * 否则用户想终止任务时按什么都没用,只能看着模型继续请求下一个工具
     * ({@code resolvePermissionIfPending} 返回 true 会让 {@code handle(key)} 不执行)。
     *
     * <p>处置顺序很关键:<b>先按 DENY 应答把 worker 解开,再把键交回</b>
     * (返回 false)。反过来(直接返回 false 不答)会让 worker 永久停在 {@code wait()} 上 ——
     * 键去走普通分发,而这个请求永远不会有人应答。
     *
     * <p><b>只放行 ESC / CTRL_C,不要放宽到"所有非 CHAR 键"</b>:方向键 / TAB / PAGE_UP /
     * PAGE_DOWN / HOME / END 若也交回 {@code handle()},提示挂起期间会滚动、翻页、折叠面板 ——
     * 用户只是想回答"允不允许",却在界面上看到一堆无关动作。其余非 CHAR 键继续被消费并
     * 按 DENY 处理(见 {@code FullscreenPermissionPromptTest} 的 keysThatMustDeny)。
     *
     * <p>生产路径下提示挂起时 {@code state.busy} 恒为 true(worker 在轮内调用本方法),
     * 因此 ESC 交回后走的是 {@code handle()} 的"取消当前轮"分支,而不是退出应用。
     *
     * @param key 本次读到的键
     * @return {@code true} 表示当前有挂起的权限请求且已应答,该键不应再走普通按键分发;
     *         ESC / CTRL_C 应答后返回 {@code false},让它们继续触发取消/退出
     */
    private boolean resolvePermissionIfPending(Keys.Key key) {
        PermRequest request = permRequest;
        if (request == null) {
            return false;
        }
        // 取消键:应答 DENY 之后仍要把键交回 handle(),见方法注释的"处置顺序"
        boolean cancelKey = key != null
                && (key.type() == Keys.Type.ESC || key.type() == Keys.Type.CTRL_C);
        Approver.PermissionChoice choice = Approver.PermissionChoice.DENY;
        if (key != null && key.type() == Keys.Type.CHAR) {
            char answer = Character.toLowerCase((char) key.code());
            choice = switch (answer) {
                case 'y' -> Approver.PermissionChoice.ALLOW_ONE;
                case 's' -> Approver.PermissionChoice.ALLOW_SESSION;
                case 'p' -> "Bash".equals(request.spec.name())
                        ? Approver.PermissionChoice.ALLOW_FOREVER
                        : Approver.PermissionChoice.DENY;
                default -> Approver.PermissionChoice.DENY;
            };
        }
        synchronized (request) {
            request.result = choice;
            request.answered = true;
            request.notifyAll();
            // R540:**应答即结束 pending**,不等 worker 的 finally。否则"已答完、worker 尚未
            // 回到 finally"这段窗口里再进来一个键,会命中同一个 request 并把 result 覆盖掉 ——
            // 用户按了 y,工具却被拒(方向 fail-safe,但结果与用户意图相反)。
            // 与 worker 的 finally 同款条件:只清自己那个,不误伤后续请求。
            if (permRequest == request) {
                permRequest = null;
            }
        }
        dirty.set(true);
        return !cancelKey;
    }

    /**
     * 一次权限询问的挂起请求(SP2b)。
     *
     * <p>monitor 就是本对象自身:worker 在 {@code synchronized (request)} 里
     * {@code wait()},主线程在同样的锁里 {@code notifyAll()},以此来跨线程传递应答。
     */
    private static final class PermRequest {
        /** 待确认的工具声明(渲染提示行需要 {@code spec.name()})。 */
        final dev.jclaudecode.tool.ToolSpec spec;
        /** 用户的应答结果(主线程写入)。 */
        Approver.PermissionChoice result;
        /** 是否已应答(防止 {@code wait()} 被虚假唤醒后提前返回)。 */
        boolean answered;

        /**
         * @param spec 待确认的工具声明
         */
        PermRequest(dev.jclaudecode.tool.ToolSpec spec) {
            this.spec = spec;
        }
    }

    /**
     * 连接 .mcp.json(与 Cli 同行为):单 server 失败警告跳过。
     *
     * <p>失败只写 {@code state.notice}(一次性提示),不抛异常:
     * 一个 MCP server 挂掉不应导致整个 TUI 起不来。
     */
    private void connectMcp() {
        // R470:同名 server 告警——工具名前缀 = serverName,同名前缀会互相覆盖,必须显式提示
        java.util.Set<String> seenNames = new java.util.HashSet<>();
        for (McpConfig.Server server : McpConfig.loadServers(cwd)) {
            if (!seenNames.add(server.name())) {
                System.err.println("[警告] 存在多个同名 MCP server \"" + server.name()
                        + "\",后注册的会覆盖先注册的工具;请在 .mcp.json 里改名区分");
            }
            try {
                McpClient client = McpClient.connect(Transports.forServer(server), server.name());
                for (McpClient.ToolSpec tool : client.tools()) {
                    McpTool.registerWarnOnCollision(tools, server.name(), new McpTool(client, tool));
                }
                // R469:server 推送 tools/list_changed → 重拉并替换本 server 的注册
                // R539:注册名是**净化后**的 server 名(McpTool.registeredToolName 把 . / 空格 /
                // 中文一律换成 _),此处此前手拼原始名 server.name() + "_" + t.name(),
                // 两者在 server 名含特殊字符时不等 → 旧工具注销不掉、新工具再注册,工具表出现
                // 重复条目(模型看到变胖且重复的 tools,还可能选错)。统一走 McpTool.unregister,
                // 与注册名同源。
                client.onToolsChanged(() -> {
                    try {
                        client.tools().forEach(t -> McpTool.unregister(tools, server.name(), t.name()));
                        for (McpClient.ToolSpec tool : client.refreshTools()) {
                            McpTool.registerWarnOnCollision(tools, server.name(), new McpTool(client, tool));
                        }
                    } catch (Exception ignored) {
                        // 刷新失败保留旧注册(drainPush 已打日志)
                    }
                });
                // resources/prompts 包装工具(FR-54 / ADR-010):capability 声明才注册
                if (client.hasResources()) {
                    McpTool.registerWarnOnCollision(tools, server.name(), new McpResourceTool(client));
                }
                if (client.hasPrompts()) {
                    McpTool.registerWarnOnCollision(tools, server.name(), new McpPromptTool(client));
                }
                mcpClients.add(client);
            } catch (Exception e) {
                state.notice = "[警告] MCP " + server.name() + " 连接失败,已跳过: " + e.getMessage();
            }
        }
    }

    /**
     * 会话短标签(前 8 位,状态行用)。
     *
     * @param session 会话
     * @return 会话 id 的前 8 位;不足 8 位时原样返回
     */
    private static String shortSession(Session session) {
        String id = session.sessionId();
        return id.length() <= 8 ? id : id.substring(0, 8);
    }

    /**
     * 退出清理:停循环 → 中断并等待 worker / goal 驱动线程 → 关闭 MCP → 还原终端。
     *
     * <p>顺序有讲究:必须先退出事件循环再动终端,否则主线程还在往已关闭的终端写;
     * 且终端属性还原放在 {@code finally} 里——即使 {@code exit_ca_mode} 抛出
     * (例如管道已关闭),也要尽力把用户终端从 raw 模式救回来。
     *
     * @throws IOException 终端关闭失败(属性还原失败不会抛出,仅被忽略)
     */
    @Override
    public void close() throws IOException {
        running.set(false);
        if (worker != null && worker.isAlive()) {
            worker.interrupt();
            try {
                worker.join(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        // B4(P2):goal 驱动线程(jcc-tui-goal,见字段 goalDriver)同样要在退出时被收口。
        // 修复前 close() 只中断 worker:终端已还原、MCP 已关闭,而驱动线程可能仍在
        // 发网络请求 / 写 session 转写。/goal stop 快路径(见 hSlashGoal)特意补了
        // loop.cancelCurrentTurn(),退出路径却漏了 —— 这里与 worker 同口径:
        // 先 cancelCurrentTurn() 让当前轮按 cancelled 收口(协作式取消),再 interrupt()
        // 打断网络/闩等阻塞点,最后有界 join,不把退出拖住。
        Thread driver = goalDriver;
        if (driver != null && driver.isAlive()) {
            if (loop != null) {
                loop.cancelCurrentTurn();
            }
            driver.interrupt();
            try {
                driver.join(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        for (McpClient client : mcpClients) {
            try {
                client.close();
            } catch (Exception ignored) {
            }
        }
        if (terminal != null) {
            try {
                terminal.writer().print("\u001B[?2004l");
                terminal.puts(InfoCmp.Capability.exit_ca_mode);
                terminal.puts(InfoCmp.Capability.cursor_visible);
                terminal.flush();
            } finally {
                // 还原 raw 模式之前的终端属性,再关闭
                if (savedAttributes != null) {
                    try {
                        terminal.setAttributes(savedAttributes);
                    } catch (RuntimeException e) {
                        // 终端已失效(如管道已关闭),忽略
                    }
                }
                terminal.close();
            }
        }
    }
}
