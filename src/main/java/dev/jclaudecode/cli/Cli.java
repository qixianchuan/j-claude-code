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
import dev.jclaudecode.tool.PermissionGate;
import dev.jclaudecode.tool.ReadTool;
import dev.jclaudecode.tool.RepoMapTool;
import dev.jclaudecode.tool.ToolRegistry;
import dev.jclaudecode.tool.ToolSearchTool;
import dev.jclaudecode.tool.ToolSpec;
import dev.jclaudecode.tool.WriteTool;
import dev.jclaudecode.tui.Tui;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 极简 CLI(FR-30):交互模式 + headless 预留(-p,FR-33)。
 * v0.1 用 stdin 逐行输入;真正的 TUI(区块渲染)是 P2(FR-32)。
 *
 * 注意:交互模式的用户输入与权限确认必须共享同一个 BufferedReader,
 * 避免两个缓冲层抢 System.in 导致丢行。
 */
public final class Cli {

    private Cli() {
    }

    public static int run(String[] args) {
        String printPrompt = null;
        boolean bypass = false;
        boolean planAtStartup = false;
        String resumeSession = null;
        String modelOverride = null;
        String systemPromptFile = null;
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "-p", "--print" -> printPrompt = "";
                case "--dangerously-skip-permissions" -> bypass = true;
                case "-h", "--help" -> {
                    help(System.out);
                    return 0;
                }
                case "--resume" -> resumeSession = "";
                case "--plan" -> planAtStartup = true;
                case "--system-prompt" -> {
                    if (i + 1 >= args.length) {
                        System.err.println("--system-prompt 需要一个文件路径(内容将覆盖内置默认系统提示词)");
                        return 2;
                    }
                    systemPromptFile = args[++i];
                }
                case "--model", "-m" -> {
                    if (i + 1 >= args.length) {
                        System.err.println("--model 需要一个模型名(如 claude-sonnet-4-6 / gpt-4o-mini)");
                        return 2;
                    }
                    modelOverride = args[++i];
                }
                default -> {
                    if (printPrompt != null && printPrompt.isEmpty()) {
                        printPrompt = arg;
                    } else if (resumeSession != null && resumeSession.isEmpty()) {
                        resumeSession = arg;
                    } else {
                        System.err.println("未知参数: " + arg + "(见 --help)");
                        return 2;
                    }
                }
            }
        }

        Path cwd = Path.of("").toAbsolutePath().normalize();
        ToolRegistry tools = defaultTools();
        PermissionGate gate = PermissionGate.defaults();
        gate.setBypassAll(bypass);
        // 分层组装一次,贯穿 resume/headless/interactive(ADR-011;每轮动态段由 AgentLoop 组装时已含启动时 cwd/os/date)
        String systemPrompt = assembledSystemPrompt(cwd, systemPromptFile);

        // 恢复会话:先取 meta 里的默认模型(--model 旗标优先),再建 provider(notes/14 D3)
        if (resumeSession != null) {
            return resumeSession(resumeSession, cwd, tools, gate, bypass, modelOverride, systemPrompt);
        }

        ChatProvider provider;
        try {
            provider = Providers.fromEnv(modelOverride);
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

        if (printPrompt != null) {
            return headless(newLoop(provider, tools, gate, approverFor(bypass, null),
                    session, cwd, ToolObserver.noop(), systemPrompt), printPrompt);
        }
        return interactive(provider, tools, gate, session, cwd, bypass, planAtStartup, systemPrompt);
    }

    /** 注册全套默认工具(FR-10~17 + FR-18 ToolSearch)。 */
    private static ToolRegistry defaultTools() {
        ToolRegistry tools = new ToolRegistry();
        tools.register(new BashTool());
        tools.register(new ReadTool());
        tools.register(new EditTool());
        tools.register(new WriteTool());
        tools.register(new GlobTool());
        tools.register(new GrepTool());
        tools.register(new RepoMapTool());
        tools.register(new ToolSearchTool(tools)); // 检索全部注册工具(内置+MCP,FR-18/notes/30)
        return tools;
    }

    /** 统一构建 AgentLoop(初始与 /model 重建共用,notes/14 D2);systemPrompt 为分层组装结果。 */
    private static AgentLoop newLoop(ChatProvider provider, ToolRegistry tools, PermissionGate gate,
            Approver approver, Session session, Path cwd, ToolObserver observer, String systemPrompt) {
        return new AgentLoop(provider, tools, gate, approver, session, cwd, systemPrompt,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS, observer);
    }

    /**
     * 分层组装系统提示词(ADR-011 / notes/26):override(--system-prompt 文件)覆盖默认,
     * settings system_append 追加,尾部动态上下文{cwd, platform, date}。
     * override 文件缺失 → 警告退回默认;均无 → 纯默认。
     */
    private static String assembledSystemPrompt(Path cwd, String overrideFile) {
        String override = null;
        if (overrideFile != null) {
            Path file = Path.of(overrideFile);
            if (file.isAbsolute() || java.nio.file.Files.exists(file)) {
                try {
                    override = java.nio.file.Files.readString(file, StandardCharsets.UTF_8);
                } catch (IOException e) {
                    System.err.println("[警告] --system-prompt 文件读取失败,退回默认系统提示词: "
                            + overrideFile + " (" + e.getMessage() + ")");
                }
            } else {
                System.err.println("[警告] --system-prompt 文件不存在,退回默认系统提示词: " + overrideFile);
            }
        }
        String append = dev.jclaudecode.tool.SettingsManager.loadSystemAppend(cwd).systemAppend();
        return SystemPrompts.build(override, append, cwd.toString(),
                System.getProperty("os.name", ""));
    }

    private static final ObjectMapper META = new ObjectMapper();

    /** session_meta 首行(JSON):provider/model/createdAt(notes/14 D3)。 */
    private static String metaFor(ChatProvider provider, Session session) {
        ObjectNode node = META.createObjectNode();
        node.put("type", "session_meta");
        node.put("sessionId", session.sessionId());
        node.put("provider", provider.info().id());
        node.put("model", provider.info().model());
        node.put("createdAt", Instant.now().toString());
        return node.toString();
    }

    /** 从会话 meta 读出模型(缺省 null)。 */
    private static String metaModelOf(Session session) {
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

    /**
     * 权限确认:
     * - bypass → 全放行;
     * - headless(reader == null)→ 安全默认拒绝(写操作会以 is_error 回给模型);
     * - 交互 → 逐条询问(reader 与主输入共用,防止缓冲区抢读)。
     */
    private static Approver approverFor(boolean bypass, BufferedReader reader) {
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
                    String answer = line.strip().toLowerCase();
                    // 永久允许仅 Bash 命令(文件修改只到会话,官方口径 notes/04 §1)
                    return switch (answer) {
                        case "s", "session" -> Approver.PermissionChoice.ALLOW_SESSION;
                        case "p", "forever" -> bash ? Approver.PermissionChoice.ALLOW_FOREVER : Approver.PermissionChoice.DENY;
                        case "y", "yes", "" -> Approver.PermissionChoice.ALLOW_ONE;
                        default -> Approver.PermissionChoice.DENY;
                    };
                } catch (IOException e) {
                    return Approver.PermissionChoice.DENY;
                }
            }
        };
    }

    /**
     * /model 输入处理(notes/14 D2):无参打印当前模型并返回原 provider;
     * 有参时构建新 provider(可能抛 RuntimeException:密钥缺失等)。
     */
    private static ChatProvider handleModelInput(ChatProvider current, String input, PrintStream out) {
        String modelName = input.equals("/model") ? null : input.substring("/model ".length()).strip();
        if (modelName == null || modelName.isEmpty()) {
            out.println("当前模型: " + current.info().displayName());
            out.println("用法: /model <模型名> 切换模型(会话与历史保留)");
            return current;
        }
        return Providers.fromEnv(modelName);
    }
    /**
     * 连接 .mcp.json 配置的全部 MCP server 并注册其工具(notes/15 §6)。
     * 单 server 失败 → 警告跳过,不崩(FR-53);headless(-p)不连。
     * 返回连接列表,调用方负责退出时 close。
     */
    private static List<McpClient> connectMcp(Path cwd, ToolRegistry tools) {
        List<McpClient> clients = new ArrayList<>();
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

    private static void closeMcp(List<McpClient> clients) {
        for (McpClient client : clients) {
            try {
                client.close();
            } catch (Exception ignored) {
                // 退出清理,失败忽略
            }
        }
    }
    private static int headless(AgentLoop loop, String prompt) {
        try {
            // headless 模式允许更长超时;真机验证发现编辑场景可能需要多轮工具调用
            AgentLoop.TurnResult result = loop.runOnce(prompt, text -> {
            });
            // FR-33:结构化输出(极简 JSON,单行,可被 CI 消费)
            System.out.println("{\"stopReason\":\"" + escape(result.stopReason())
                    + "\",\"toolTurns\":" + result.toolTurns()
                    + ",\"text\":" + jsonString(result.finalText()) + "}");
            return "max_turns".equals(result.stopReason()) ? 2 : 0;
        } catch (InterruptedException e) {
            System.err.println("中断");
            return 130;
        } catch (Exception e) {
            System.err.println("错误: " + e.getMessage());
            return 1;
        }
    }

    private static int interactive(
            ChatProvider provider, ToolRegistry tools, PermissionGate gate,
            Session session, Path cwd, boolean bypass, boolean planAtStartup, String systemPrompt) {

        // plan 模式(ADR-003 round 25 / notes/25):启动旗标 --plan → 交互初始即 plan
        if (planAtStartup && !bypass) {
            gate.setPlanMode(true);
        }

        // v0.4 SP2a:真机 tty + ANSI 且未禁用 → 全屏 TUI;失败回退区块模式(ADR-008 §5)。
        // plan 模式暂强制区块模式(全屏审批 UI 未实现,notes/25 D5 范围)
        if (!gate.isPlanMode() && dev.jclaudecode.tui.Fullscreen.supported()) {
            try {
                return dev.jclaudecode.tui.Fullscreen.runAll(provider, tools, gate, session, cwd, bypass);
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

        AgentLoop loop = newLoop(provider, tools, gate, approver, session, cwd, observer, systemPrompt);
        List<McpClient> mcpClients = connectMcp(cwd, tools);

        try {
            while (true) {
                out.println();
                out.print("你> ");
                out.flush();
                String line = reader.readLine();
                if (line == null) {
                    out.println();
                    break;
                }
                String input = line.strip();
                if (input.isEmpty()) {
                    continue;
                }
                if (input.equals("exit") || input.equals("/exit") || input.equals("quit")) {
                    break;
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
                        try {
                            provider = switched;
                            session.writeMeta(metaFor(provider, session));
                            loop = newLoop(provider, tools, gate, approver, session, cwd, observer, systemPrompt);
                            out.println("[已切换模型] " + provider.info().displayName());
                        } catch (IOException e) {
                            out.println("[切换失败] " + e.getMessage());
                        }
                    }
                    continue;
                }
                if (input.equals("/compact")) {
                    // 手动全量压缩(FR-31,v0.2)
                    String summary = loop.fullCompactNow();
                    if (summary == null) {
                        out.println("[无需压缩或压缩失败,继续对话]");
                    }
                    continue;
                }
                if (input.equals("/plan")) {
                    // plan 模式切换(ADR-003 round 25 / notes/25):规划(只读)↔ 执行
                    boolean now = !gate.isPlanMode();
                    if (now && bypass) {
                        out.println("[--dangerously-skip-permissions 下不可用 plan 模式]");
                    } else {
                        gate.setPlanMode(now);
                        out.println(now ? "[plan 模式开:只读探索,不会修改文件]"
                                : "[plan 模式关:可正常执行写操作]");
                    }
                    continue;
                }
                out.println(Tui.userHeader(ansi));
                out.println(input);
                out.println(Tui.assistantHeader(ansi));
                AgentLoop.TurnResult result = loop.runOnce(input, text -> out.print(Tui.stripAnsi(text)));
                out.println();
                out.println(Tui.sep(ansi));
                out.println(Tui.footer(ansi, provider.info().model(), result.tokenStatus(), shortSession(session)));
                // plan 模式轮末审批(ADR-003 round 25 / notes/25 D4):计划呈现在文本里,
                // end_turn 后问批准;批准 → 退出 plan 继续执行,否则留在 plan
                if (gate.isPlanMode() && "end_turn".equals(result.stopReason())) {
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
        } catch (InterruptedException e) {
            out.println("\n[已中断,回到输入态]");
        } catch (IOException e) {
            out.println("\n[出错] " + e.getMessage());
            return 1;
        } finally {
            closeMcp(mcpClients);
        }
        return 0;
    }

    private static int resumeSession(String sessionIdArg, Path cwd, ToolRegistry tools, PermissionGate gate,
            boolean bypass, String modelOverride, String systemPrompt) {
        try {
            Path transcriptFile;
            if (sessionIdArg.contains("/") || sessionIdArg.contains("\\") || sessionIdArg.endsWith(".jsonl")) {
                transcriptFile = Path.of(sessionIdArg);
            } else {
                List<Path> sessions = Session.listSessions(cwd);
                transcriptFile = sessions.stream()
                        .filter(p -> p.getFileName().toString().startsWith(sessionIdArg))
                        .findFirst()
                        .orElseThrow(() -> new IOException("未找到匹配的会话: " + sessionIdArg));
            }
            System.err.println("恢复会话: " + transcriptFile);
            Session session = Session.resume(transcriptFile);
            System.err.println("已恢复 " + session.messages().size() + " 条历史消息");

            // 默认模型:--model 旗标优先,否则沿用会话 meta 记录的模型(notes/14 D3)
            String model = modelOverride;
            if (model == null || model.isBlank()) {
                String fromMeta = metaModelOf(session);
                if (fromMeta != null) {
                    System.err.println("恢复会话模型: " + fromMeta);
                    model = fromMeta;
                }
            }
            ChatProvider provider = Providers.fromEnv(model);
            System.err.println("对话模型: " + provider.info().displayName());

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
            AgentLoop loop = newLoop(provider, tools, gate, approver, session, cwd, observer, systemPrompt);
            List<McpClient> mcpClients = connectMcp(cwd, tools);

            PrintStream out = System.out;
            try {
            while (true) {
                out.println();
                out.print("你> ");
                out.flush();
                String line = reader.readLine();
                if (line == null) break;
                String input = line.strip();
                if (input.isEmpty()) continue;
                if (input.equals("exit") || input.equals("/exit") || input.equals("quit")) break;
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
                            loop = newLoop(provider, tools, gate, approver, session, cwd, observer, systemPrompt);
                            out.println("[已切换模型] " + provider.info().displayName());
                        } catch (IOException e) {
                            out.println("[切换失败] " + e.getMessage());
                        }
                    }
                    continue;
                }
                if (input.equals("/compact")) {
                    String summary = loop.fullCompactNow();
                    if (summary == null) {
                        out.println("[无需压缩或压缩失败,继续对话]");
                    }
                    continue;
                }
                out.println(Tui.userHeader(ansi));
                out.println(input);
                out.println(Tui.assistantHeader(ansi));
                AgentLoop.TurnResult result = loop.runOnce(input, text -> out.print(Tui.stripAnsi(text)));
                out.println();
                out.println(Tui.sep(ansi));
                out.println(Tui.footer(ansi, provider.info().model(), result.tokenStatus(), shortSession(session)));
            }
            } finally {
                closeMcp(mcpClients);
            }
            return 0;
        } catch (InterruptedException e) {
            System.out.println("\n[已中断]");
            return 130;
        } catch (Exception e) {
            System.err.println("恢复失败: " + e.getMessage());
            return 1;
        }
    }

    /** 会话短标签(前 8 位,状态行用)。 */
    private static String shortSession(Session session) {
        String id = session.sessionId();
        return id.length() <= 8 ? id : id.substring(0, 8);
    }

    private static String summarize(JsonNode input) {
        if (input == null) {
            return "";
        }
        String flat = input.toString();
        return flat.length() <= 120 ? flat : flat.substring(0, 120) + "…";
    }

    private static void help(PrintStream out) {
        out.println("jClaudeCode " + version() + " —— 终端 AI 编程助手(Java)");
        out.println();
        out.println("用法:");
        out.println("  jcc                    交互模式(写文件/命令会先询问)");
        out.println("  jcc -p \"<任务描述>\"      headless 单次执行(输出 JSON,供 CI 使用;写操作默认拒绝)");
        out.println("  jcc --dangerously-skip-permissions   跳过权限确认(危险!)");
        out.println("  jcc --resume <id|path>  恢复已有会话(交互模式继续对话,沿用原会话模型)");
        out.println("  jcc --model <name>   指定模型(如 claude-sonnet-4-6 / gpt-4o-mini)");
        out.println();
        out.println("交互内斜杠命令:");
        out.println("  /exit 退出  /compact 手动压缩上下文  /model [模型名] 查看/切换模型");
        out.println("界面:真机 tty 下默认全屏 TUI(↑↓滚动/PgUp PgDn 翻页/Ctrl+L 重绘/ESC 退出);JCC_TUI=0 或非 tty 回退区块模式");
        out.println();
        out.println("环境变量:");
        out.println("  ANTHROPIC_API_KEY  必填;JCC_PROVIDER=anthropic(默认)");
    }

    private static String escape(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String jsonString(String s) {
        return "\"" + escape(s == null ? "" : s) + "\"";
    }

    /**
     * 运行时版本:优先读 jar Manifest 的 Implementation-Version(shade 写入,pom 单一来源);
     * 非打包环境(IDE/测试)回退到 pom 属性一致的常量。
     */
    private static String version() {
        String v = Cli.class.getPackage().getImplementationVersion();
        return (v == null || v.isBlank()) ? "0.4.0-dev" : v;
    }
}
