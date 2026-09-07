package dev.jclaudecode.tui;

import dev.jclaudecode.llm.ChatProvider;
import dev.jclaudecode.llm.Providers;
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
 */
public final class Fullscreen implements AutoCloseable {

    private static final int PAGE = 10;

    private final ChatProvider provider;
    private final ToolRegistry tools;
    private final PermissionGate gate;
    private final Session session;
    private final Path cwd;
    private final boolean bypass;

    private Terminal terminal;
    /** 进入全屏前的终端属性:退出时必须还原,否则用户终端停留在 raw 模式。 */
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

    private Fullscreen(ChatProvider provider, ToolRegistry tools, PermissionGate gate,
                       Session session, Path cwd, boolean bypass) {
        this.provider = provider;
        this.tools = tools;
        this.gate = gate;
        this.session = session;
        this.cwd = cwd;
        this.bypass = bypass;
    }

    /** 是否可用全屏:真实 tty + ANSI 开启 + JCC_TUI 未禁用。 */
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

    /** 入口:构建全屏应用并跑事件循环;任何初始化失败抛 IOException,由 Cli 回退。 */
    public static int runAll(ChatProvider provider, ToolRegistry tools, PermissionGate gate,
                             Session session, Path cwd, boolean bypass) throws IOException, InterruptedException {
        try (Fullscreen app = new Fullscreen(provider, tools, gate, session, cwd, bypass)) {
            return app.loop();
        }
    }

    private int loop() throws IOException {
        Terminal built = TerminalBuilder.builder().system(true).dumb(false).build();
        this.terminal = built;
        // JLine 的 Terminal 没有 leaveRawMode():close() 只关闭流,不还原属性。
        // 不保存/还原会让用户退出后终端停在 raw 模式(不回显、Ctrl+C 失效),只能 reset。
        this.savedAttributes = built.getAttributes();
        built.enterRawMode();
        built.puts(InfoCmp.Capability.enter_ca_mode);
        built.puts(InfoCmp.Capability.cursor_invisible);
        built.flush();
        this.reader = built.reader();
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
            refreshSizeIfNeeded();
            if (dirty.get() || key != null) {
                dirty.set(false);
                Layout.Frame frame;
                synchronized (state) {
                    PermRequest pending = permRequest;
                    state.permissionText = pending == null ? ""
                            : "⚠ 允许执行 " + pending.spec.name() + "? [y=一次 / s=会话 / p=永久(Bash) / n=拒绝]";
                    frame = Layout.compose(last == null ? built.getHeight() : lastHeight(),
                            built.getWidth(), state, true, palette);
                }
                List<Layout.Diff> diffs = Layout.diff(last, frame);
                for (Layout.Diff d : diffs) {
                    built.writer().print("\u001B[" + (d.row() + 1) + ";1H\u001B[2K" + d.content());
                }
                built.flush();
                last = frame;
                lastWidth = built.getWidth();
                lastHeight = built.getHeight();
            }
        }
        return 0;
    }

    private int lastHeight() {
        return lastHeight;
    }

    private void refreshSizeIfNeeded() throws IOException {
        if (terminal.getWidth() != lastWidth || terminal.getHeight() != lastHeight) {
            // 尺寸变化:清空重建(简单策略)
            terminal.puts(InfoCmp.Capability.clear_screen);
            terminal.flush();
            dirty.set(true);
        }
    }

    private void handle(Keys.Key key) {
        switch (key.type()) {
            case CHAR -> insertChar(key.code());
            case ENTER -> submit();
            case BACKSPACE -> deleteChar();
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
                }
            }
            case CTRL_C -> {
                if (state.busy) {
                    state.notice = "(运行中,ESC 等待完成或稍后再试)";
                } else {
                    running.set(false);
                }
            }
            default -> {
                // TAB/LEFT/RIGHT 暂不处理(SP2b)
            }
        }
    }

    private void insertChar(int c) {
        if (state.busy) {
            return;
        }
        if (c >= 0 && c <= 0xFFFF) {
            char ch = (char) c;
            int pos = Math.min(state.cursor, state.input.length());
            state.input = state.input.substring(0, pos) + ch + state.input.substring(pos);
            state.cursor = pos + 1;
            dirty.set(true);
        }
    }

    private void deleteChar() {
        if (state.busy || state.input.isEmpty()) {
            return;
        }
        int pos = Math.min(state.cursor, state.input.length());
        if (pos == 0) {
            return;
        }
        state.input = state.input.substring(0, pos - 1) + state.input.substring(pos);
        state.cursor = pos - 1;
        dirty.set(true);
    }

    private void moveCursor(int delta) {
        if (state.busy) {
            return;
        }
        state.cursor = Math.max(0, Math.min(state.input.length(), state.cursor + delta));
        dirty.set(true);
    }

    private void scrollBy(int delta) {
        state.scroll = Math.max(0, state.scroll + delta);
        dirty.set(true);
    }

    private void submit() {
        if (state.busy) {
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
        startWorker(text);
    }

    /** /exit /compact /model;返回 true 表示已消费。 */
    private boolean slashCommand(String text) {
        if (text.equals("/exit") || text.equals("/quit")) {
            running.set(false);
            return true;
        }
        if (text.equals("/compact") || text.startsWith("/compact ")) {
            try {
                String summary = loop.fullCompactNow();
                state.notice = summary == null ? "(无需压缩或压缩失败)" : "(已压缩: " + Tui.stripAnsi(summary) + ")";
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                state.notice = "(压缩已中断)";
            } catch (RuntimeException e) {
                // 收窄兜底范围:原本的 catch (Exception) 会掩盖 NPE 这类编程错误
                // (字段 loop 未赋值时 /compact 必 NPE,却只提示 "(压缩出错 null)")。
                state.notice = "(压缩出错 " + e.getClass().getSimpleName() + ": " + e.getMessage() + ")";
            }
            dirty.set(true);
            return true;
        }
        if (text.equals("/model") || text.startsWith("/model ")) {
            String name = text.equals("/model") ? null : text.substring("/model ".length()).strip();
            if (name == null || name.isEmpty()) {
                state.notice = "当前模型: " + provider.info().displayName() + "(/model <name> 切换)";
            } else {
                try {
                    ChatProvider next = Providers.fromEnv(name);
                    loop = newLoop(next);
                    state.model = next.info().model();
                    state.notice = "已切换模型: " + next.info().displayName();
                } catch (RuntimeException e) {
                    state.notice = "切换失败: " + e.getMessage();
                }
            }
            dirty.set(true);
            return true;
        }
        return false;
    }

    private void startWorker(String text) {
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
                result = currentLoop.runOnce(text, delta -> appendAssistant(delta));
                synchronized (state) {
                    state.tokenStatus = result.tokenStatus();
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

    private void appendAssistant(String text) {
        UiState.Block block = currentAssistant.get();
        if (block == null) {
            return;
        }
        synchronized (state) {
            block.append(text);
        }
        dirty.set(true);
    }

    private AgentLoop newLoop(ChatProvider p) {
        return new AgentLoop(p, tools, gate,
                bypass ? Approver.alwaysAllow() : approver(),
                session, cwd, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS, ToolObserver.noop());
    }

    private AgentLoop newLoop(ChatProvider p, ToolObserver observer) {
        return new AgentLoop(p, tools, gate,
                bypass ? Approver.alwaysAllow() : approver(),
                session, cwd, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS, observer);
    }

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
                    permRequest = null;
                }
                return request.result;
            }
        };
    }

    /** 主线程应答权限询问;返回 true 表示已消费该键。 */
    private boolean resolvePermissionIfPending(Keys.Key key) {
        PermRequest request = permRequest;
        if (request == null) {
            return false;
        }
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
        }
        dirty.set(true);
        return true;
    }

    /** 一次权限询问的挂起请求(SP2b)。 */
    private static final class PermRequest {
        final dev.jclaudecode.tool.ToolSpec spec;
        Approver.PermissionChoice result;
        boolean answered;

        PermRequest(dev.jclaudecode.tool.ToolSpec spec) {
            this.spec = spec;
        }
    }

    /** 连接 .mcp.json(与 Cli 同行为):单 server 失败警告跳过。 */
    private void connectMcp() {
        for (McpConfig.Server server : McpConfig.loadServers(cwd)) {
            try {
                McpClient client = McpClient.connect(Transports.forServer(server), server.name());
                for (McpClient.ToolSpec tool : client.tools()) {
                    tools.register(new McpTool(client, tool));
                }
                // resources/prompts 包装工具(FR-54 / ADR-010):capability 声明才注册
                if (client.hasResources()) {
                    tools.register(new McpResourceTool(client));
                }
                if (client.hasPrompts()) {
                    tools.register(new McpPromptTool(client));
                }
                mcpClients.add(client);
                } catch (Exception e) {
                state.notice = "[警告] MCP " + server.name() + " 连接失败,已跳过: " + e.getMessage();
            }
        }
    }

    private static String shortSession(Session session) {
        String id = session.sessionId();
        return id.length() <= 8 ? id : id.substring(0, 8);
    }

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
        for (McpClient client : mcpClients) {
            try {
                client.close();
            } catch (Exception ignored) {
            }
        }
        if (terminal != null) {
            try {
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