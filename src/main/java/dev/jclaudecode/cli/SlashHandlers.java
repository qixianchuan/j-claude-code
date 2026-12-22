package dev.jclaudecode.cli;

import dev.jclaudecode.llm.ChatProvider;
import dev.jclaudecode.llm.UsageTracker;
import dev.jclaudecode.loop.AgentLoop;
import dev.jclaudecode.mcp.McpClient;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.tool.BackgroundTasks;
import dev.jclaudecode.tool.ChangeDiff;
import dev.jclaudecode.tool.Checkpoints;
import dev.jclaudecode.tool.PermissionGate;
import dev.jclaudecode.tool.TodoStore;
import dev.jclaudecode.tool.ToolException;
import dev.jclaudecode.tool.ToolRegistry;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 斜杠命令共享 handler（§2.8 第二阶段）：把原先散在 REPL {@code Cli.runRepl} 与 TUI
 * {@code Fullscreen.hXxx} 里的参数解析、副作用和单行摘要合并为同一实现，返回
 * {@link SlashOutput}，两端只选自己的输出槽渲染。
 *
 * <p>第 43 批先收口 6 条已有公共纯函数的命令：{@code /tasks}、{@code /sessions}、
 * {@code /cleanup}、{@code /export}、{@code /audit}、{@code /mcp}；第 44 批继续合并
 * {@code /history}、{@code /usage}、{@code /mode}、{@code /todo}、{@code /effort}、
 * {@code /trust-hooks}、{@code /trust-mcp}、{@code /restore}、{@code /clear}、{@code /rewind}；
 * 第 45 批继续合并 {@code /compact}、{@code /status}、{@code /init}。
 */
public final class SlashHandlers {

    private SlashHandlers() {
    }

    /** /tasks：无参或非 kill 参数=后台任务列表；{@code kill <编号>}=终止任务。 */
    public static SlashOutput tasks(Path cwd, String arg) {
        String a = arg == null ? "" : arg.strip();
        if (a.equals("kill") || a.startsWith("kill ")) {
            String num = a.substring("kill".length()).strip();
            try {
                return SlashOutput.same(new BackgroundTasks(cwd).kill(Integer.parseInt(num)));
            } catch (NumberFormatException e) {
                return SlashOutput.same("[/tasks] 用法: /tasks kill <编号>");
            }
        }
        String listing = new BackgroundTasks(cwd).list();
        String[] lines = listing.split("\n");
        long running = Arrays.stream(lines).filter(l -> l.contains("[运行中]")).count();
        String notice = lines.length == 1 ? listing
                : lines[0] + "(运行中 " + running + ";详情: Read 任务日志,终止: /tasks kill <编号>)";
        return SlashOutput.of(listing, notice);
    }

    /** /sessions：会话列表/rename/rm/find；TUI 单行槽给首条摘要 + 指路 REPL。 */
    public static SlashOutput sessions(Path cwd, String arg) {
        return sessionsFromResult(Cli.handleSessions(cwd, arg));
    }

    /** 测试接缝：把 {@code Cli.handleSessions} 的多行结果压成输出槽。 */
    static SlashOutput sessionsFromResult(String result) {
        String[] lines = result.split("\n");
        if (lines.length <= 1) {
            return SlashOutput.same(result);
        }
        String notice = lines[0].strip() + " 首条: " + SlashOutput.shortText(lines[1].strip(), 40)
                + "(完整列表见 REPL /sessions)";
        return SlashOutput.of(result, notice);
    }

    /** /cleanup：只读报告或 apply；仅“只读报告且有可清理项”时在 TUI 摘要里提示 apply。 */
    public static SlashOutput cleanup(String arg) {
        return cleanupFromResult(Cli.handleCleanup(arg));
    }

    /** 测试接缝：/cleanup 多行结果压成输出槽。 */
    static SlashOutput cleanupFromResult(String result) {
        String[] lines = result.split("\n");
        if (lines.length <= 1) {
            return SlashOutput.same(result);
        }
        String first = lines[0].strip();
        String next = lines[1].strip();
        String hint = next.startsWith("(只读报告") ? "(确认后执行 /cleanup apply)" : "";
        return SlashOutput.of(result, first + hint);
    }

    /** /export：导出 Markdown；REPL 报告路径+字节数，TUI 单行槽报告路径。 */
    public static SlashOutput export(Session session, Path cwd, String arg) {
        String a = arg == null ? "" : arg.strip();
        try {
            Path exported = Cli.exportMarkdown(session, cwd, a.isEmpty() ? null : a);
            return SlashOutput.of("已导出: " + exported + "(" + Files.size(exported) + " 字节)",
                    "已导出: " + exported);
        } catch (IOException e) {
            return SlashOutput.of("[导出失败] " + e.getMessage(), "导出失败: " + e.getMessage());
        }
    }

    /** /audit：默认读取真实审计日志；多行结果在 TUI 单行槽只留首行。 */
    public static SlashOutput audit(String arg) {
        return auditFromResult(Cli.handleAudit(arg));
    }

    /** 测试接缝：显式指定审计文件。 */
    static SlashOutput audit(String arg, Path auditFile) {
        return auditFromResult(Cli.handleAudit(arg, auditFile));
    }

    /** 测试接缝：/audit 多行结果压成输出槽。 */
    static SlashOutput auditFromResult(String result) {
        return summarizeFirstLine(result, "(全文见 REPL /audit)");
    }

    /** /mcp：注册表为 null（TUI 首任务前）时降级提示；多行面板在 TUI 单行槽只留首行。 */
    public static SlashOutput mcp(ToolRegistry tools, List<McpClient> clients) {
        if (tools == null) {
            return SlashOutput.same("[/mcp] 未连接任何 MCP server(尚无注册表 —— 先运行一个任务)。");
        }
        return mcpFromResult(Cli.handleMcpPanel(tools, clients));
    }

    /** 测试接缝：/mcp 多行结果压成输出槽。 */
    static SlashOutput mcpFromResult(String result) {
        return summarizeFirstLine(result, "(详情见 REPL /mcp)");
    }

    /** /history：REPL 多行回看，TUI 单行摘要（最近 5 条）。 */
    public static SlashOutput history(InputHistory history) {
        var recent = history.recent(InputHistory.DEFAULT_RECENT);
        String full;
        if (recent.isEmpty()) {
            full = "[暂无历史记录]";
        } else {
            StringBuilder sb = new StringBuilder("最近 " + recent.size() + " 条输入(时间正序):");
            for (int i = 0; i < recent.size(); i++) {
                sb.append("\n  ").append(i + 1).append(". ").append(recent.get(i));
            }
            full = sb.toString();
        }
        return SlashOutput.of(full, Cli.historyNotice(recent));
    }

    /** /usage 旧入口（无会话上下文时保持既有摘要；供 TUI 降级与既有测试使用）。 */
    public static SlashOutput usage(UsageTracker tracker) {
        if (tracker == null) {
            return SlashOutput.same("(尚无用量 —— 先运行一个任务)");
        }
        return SlashOutput.of(tracker.summary(), Cli.usageNotice(tracker));
    }

    /**
     * /usage 带子命令入口（REPL/TUI 共用）：默认摘要+派生状态、{@code --detail [all]}、
     * {@code --rebuild}；REPL 取 full 多行输出，TUI 取 notice 单行摘要。
     */
    public static SlashOutput usage(UsageTracker tracker, Session session, Path cwd, String arg) {
        String full = CliReports.usageCommand(arg, session, tracker, cwd);
        String mode = arg == null ? "" : arg.strip();
        String notice;
        if (mode.isEmpty()) {
            if (tracker != null) {
                notice = Cli.usageNotice(tracker);
            } else {
                int n = session == null ? 0 : session.usages().size();
                notice = n == 0 ? "(尚无用量 —— 先运行一个任务)"
                        : "逐调用用量: " + n + " 轮(详情见 REPL /usage --detail)";
            }
        } else if ("--detail".equals(mode) || "--detail all".equals(mode)) {
            int n = session == null ? 0 : session.usages().size();
            String replayCommand = "--detail all".equals(mode) ? "/usage --detail all" : "/usage --detail";
            notice = n == 0 ? "本会话暂无逐调用用量记录"
                    : "逐调用用量: " + n + " 轮(详情见 REPL " + replayCommand + ")";
        } else if ("--rebuild".equals(mode)) {
            int nl = full.indexOf('\n');
            notice = nl >= 0 ? full.substring(0, nl) : full;
        } else {
            notice = "用法: /usage [--detail [all] | --rebuild]";
        }
        return SlashOutput.of(full, notice);
    }

    /** /mode：权限模式查询/切换（双端同一单行文案）。 */
    public static SlashOutput mode(PermissionGate gate, String arg) {
        String a = arg == null ? null : arg.strip();
        return SlashOutput.same(Cli.applyMode(gate, a == null || a.isEmpty() ? null : a));
    }

    /** /todo：REPL 多行清单，TUI 单行摘要（≤3 条全显，更多给计数）。 */
    public static SlashOutput todo(Path cwd) {
        TodoStore store = new TodoStore(cwd);
        String full;
        try {
            full = store.render();
        } catch (IOException e) {
            return SlashOutput.same("任务清单读取失败: " + e.getMessage());
        }
        return SlashOutput.of(full, todoNotice(store));
    }

    private static String todoNotice(TodoStore store) {
        List<TodoStore.Todo> todos;
        try {
            todos = store.list();
        } catch (IOException e) {
            return "任务清单读取失败: " + e.getMessage();
        }
        if (todos.isEmpty()) {
            return "(任务清单为空;模型可用 Todo 工具拆条目)";
        }
        StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (TodoStore.Todo t : todos) {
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
            }).append(SlashOutput.shortText(t.text(), 40));
            shown++;
        }
        if (todos.size() <= 3) {
            long done = todos.stream()
                    .filter(t -> t.status() == TodoStore.Status.COMPLETED).count();
            sb.append(" (").append(done).append('/').append(todos.size()).append(" 完成)");
        }
        return sb.toString();
    }

    /** /effort：会话内推理强度查询/切换（双端同一单行文案）。 */
    public static SlashOutput effort(String arg, String model) {
        String a = arg == null ? "" : arg.strip();
        return SlashOutput.same(Cli.effortLine(a, Cli::modelSupportsEffort, model));
    }

    /** /trust-hooks：REPL 允许 confirm；TUI 拒绝盲 confirm，多行预览压成单行摘要。 */
    public static SlashOutput trustHooks(Path cwd, String text, boolean allowConfirm) {
        boolean confirm = text != null && text.endsWith("confirm");
        if (confirm && !allowConfirm) {
            return trustRefusal("/trust-hooks");
        }
        return summarizeFirstLine(
                confirm ? Cli.handleTrustHooksConfirm(cwd) : Cli.handleTrustHooks(cwd),
                "(hooks 原文见 REPL 的 /trust-hooks 输出)");
    }

    /** 测试接缝：显式信任台账，避免碰真实 ~/.jclaudecode。 */
    static SlashOutput trustHooks(Path cwd, String text, boolean allowConfirm, Path trustFile) {
        boolean confirm = text != null && text.endsWith("confirm");
        if (confirm && !allowConfirm) {
            return trustRefusal("/trust-hooks");
        }
        return summarizeFirstLine(Cli.handleTrustHooks(cwd, trustFile, confirm),
                "(hooks 原文见 REPL 的 /trust-hooks 输出)");
    }

    /** /trust-mcp：与 /trust-hooks 同款两步制与单行摘要。 */
    public static SlashOutput trustMcp(Path cwd, String text, boolean allowConfirm) {
        boolean confirm = text != null && text.endsWith("confirm");
        if (confirm && !allowConfirm) {
            return trustRefusal("/trust-mcp");
        }
        return summarizeFirstLine(
                confirm ? Cli.handleTrustMcpConfirm(cwd) : Cli.handleTrustMcp(cwd),
                "(MCP 原文见 REPL 的 /trust-mcp 输出)");
    }

    /** 测试接缝：显式信任台账。 */
    static SlashOutput trustMcp(Path cwd, String text, boolean allowConfirm, Path trustFile) {
        boolean confirm = text != null && text.endsWith("confirm");
        if (confirm && !allowConfirm) {
            return trustRefusal("/trust-mcp");
        }
        return summarizeFirstLine(Cli.handleTrustMcp(cwd, trustFile, confirm),
                "(MCP 原文见 REPL 的 /trust-mcp 输出)");
    }

    /** 第 67 批 /trust-prompts：项目提示词逐文件授权（TUI 拒绝盲 confirm，与 hooks/MCP 同款两步制）。 */
    public static SlashOutput trustPrompts(Path cwd, String text, boolean allowConfirm) {
        boolean confirm = text != null && text.endsWith("confirm");
        if (confirm && !allowConfirm) {
            return trustRefusal("/trust-prompts");
        }
        return summarizeFirstLine(
                confirm ? Cli.handleTrustPromptsConfirm(cwd) : Cli.handleTrustPrompts(cwd),
                "(提示词文件清单见 REPL 的 /trust-prompts 输出)");
    }

    /** 测试接缝：显式信任台账。 */
    static SlashOutput trustPrompts(Path cwd, String text, boolean allowConfirm, Path trustFile) {
        boolean confirm = text != null && text.endsWith("confirm");
        if (confirm && !allowConfirm) {
            return trustRefusal("/trust-prompts");
        }
        return summarizeFirstLine(Cli.handleTrustPrompts(cwd, trustFile, confirm),
                "(提示词文件清单见 REPL 的 /trust-prompts 输出)");
    }

    private static SlashOutput trustRefusal(String cmd) {
        return SlashOutput.same("TUI 不展示授权原文,未执行 confirm;请到 REPL 执行 " + cmd + " confirm");
    }

    /** /restore：无参列出检查点；带参恢复（REPL 多行原文，TUI 压成单行）。 */
    public static SlashOutput restore(Checkpoints checkpoints, String arg) {
        if (checkpoints == null) {
            return SlashOutput.same("(尚无检查点 —— 先运行一个任务)");
        }
        String a = arg == null ? "" : arg.strip();
        if (a.isEmpty()) {
            String listing = checkpoints.list();
            String[] lines = listing.split("\n");
            long count = Arrays.stream(lines)
                    .filter(l -> l.stripLeading().startsWith("#"))
                    .count();
            String notice = lines.length == 1
                    ? listing
                    : lines[0] + "(共 " + count + " 项;恢复: /restore <编号>)";
            return SlashOutput.of(listing, notice);
        }
        int seq;
        try {
            seq = Integer.parseInt(a);
        } catch (NumberFormatException e) {
            return SlashOutput.of("[用法] /restore(列出检查点)或 /restore <编号>",
                    "用法: /restore(列出检查点)或 /restore <编号>");
        }
        try {
            String restored = checkpoints.restore(seq);
            return SlashOutput.of(restored, restored.replace("\n", "; "));
        } catch (IllegalArgumentException | ToolException | IOException e) {
            return SlashOutput.of("[恢复失败] " + e.getMessage(), "恢复失败: " + e.getMessage());
        }
    }

    /** /clear：清空会话上下文（REPL/TUI 文案略异，副作用同一实现）。 */
    public static SlashOutput clear(Session session) {
        try {
            session.reset();
            return SlashOutput.of(
                    "会话已清空(上下文与消息行已重置,历史压缩点已丢弃,用量记录保留)",
                    "会话已清空(上下文已重置,用量记录保留)");
        } catch (IOException e) {
            return SlashOutput.of("[清空失败] " + e.getMessage(), "清空失败: " + e.getMessage());
        }
    }

    /** /rewind：回退最近 N 轮用户输入（默认 1）；解析/副作用/双槽文案统一。 */
    public static SlashOutput rewind(Session session, String arg) {
        String a = arg == null ? "" : arg.strip();
        int turns;
        try {
            turns = a.isEmpty() ? 1 : Integer.parseInt(a);
        } catch (NumberFormatException e) {
            String msg = "/rewind [N](N 为要回退的用户输入轮数,默认 1)";
            return SlashOutput.of("[用法] " + msg, "用法: " + msg);
        }
        if (turns <= 0) {
            return SlashOutput.of("[N 必须为正整数]", "N 必须为正整数");
        }
        try {
            int removed = session.rewindTurns(turns);
            if (removed == 0) {
                return SlashOutput.same("(无可回退的轮次)");
            }
            return SlashOutput.of(
                    "[已回退 " + turns + " 轮,删除 " + removed + " 条消息]",
                    "(已回退 " + turns + " 轮,删除 " + removed + " 条消息)");
        } catch (IOException e) {
            return SlashOutput.of("[回退失败] " + e.getMessage(), "回退失败: " + e.getMessage());
        }
    }

    /** /compact：手动全量压缩；无 loop 时给既有降级提示，REPL/TUI 各取一槽。 */
    public static SlashOutput compact(AgentLoop loop, String hint) {
        if (loop == null) {
            return SlashOutput.same("(尚无上下文可压缩 —— 先运行一个任务)");
        }
        try {
            var stats = loop.fullCompactNow(hint);
            if (stats == null) {
                return SlashOutput.of("[无需压缩或压缩失败,继续对话]", "(无需压缩或压缩失败)");
            }
            StringBuilder full = new StringBuilder("[已压缩] ")
                    .append(stats.beforeTokens()).append(" → ").append(stats.afterTokens())
                    .append(" token(省 ").append(stats.savedPct()).append("%)");
            if (stats.beforeSummary() != null && !stats.beforeSummary().isBlank()) {
                full.append("\n  前: ").append(stats.beforeSummary());
            }
            if (stats.summary() != null && !stats.summary().isBlank()) {
                full.append("\n  后: ").append(stats.summary());
            }
            return SlashOutput.of(full.toString(),
                    "(已压缩: " + stats.beforeTokens() + "→" + stats.afterTokens() + " token)");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return SlashOutput.of("[压缩已中断,继续对话]", "(压缩已中断)");
        } catch (RuntimeException e) {
            String detail = e.getClass().getSimpleName() + ": " + e.getMessage();
            return SlashOutput.of("[压缩出错] " + detail, "(压缩出错 " + detail + ")");
        }
    }

    /** /status：REPL 多行状态页，TUI 单行摘要；goal 行仅 REPL 槽追加。 */
    public static SlashOutput status(ChatProvider provider, Session session, PermissionGate gate,
            boolean planFeatures, String theme, String goalLine) {
        List<String> lines = Cli.statusLines(provider, session, gate, planFeatures, theme);
        StringBuilder full = new StringBuilder("[status]");
        for (String line : lines) {
            full.append("\n  ").append(line);
        }
        if (goalLine != null && !goalLine.isBlank()) {
            full.append("\n  goal: ").append(goalLine);
        }
        return SlashOutput.of(full.toString(), String.join("  ;  ", lines));
    }

    /** /init：收集脚手架输出为多行 full 与单行方括号 notice。 */
    public static SlashOutput init(Path cwd) {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        Cli.handleInitCommand(cwd, new PrintStream(buf, true, StandardCharsets.UTF_8));
        String all = buf.toString(StandardCharsets.UTF_8).strip();
        String notice = all.isEmpty()
                ? "[/init] 无输出"
                : "[" + all.replace("\n", "; ") + "]";
        return SlashOutput.of(all, notice);
    }

    /**
     * /diff：REPL 取 full 槽（会话总览或单文件详情），TUI 取 notice 槽（总览摘要）。
     * {@code includeFull=false} 时不为 TUI 会丢弃的全文做 renderFile 计算。
     */
    public static SlashOutput diff(Path cwd, Checkpoints checkpoints, String arg,
            boolean includeFull) {
        String a = arg == null ? "" : arg.strip();
        String notice;
        if (!a.isEmpty()) {
            notice = "(TUI 仅支持 /diff 会话总览;单文件明细请在 REPL 执行 /diff " + a + ")";
        } else if (checkpoints == null) {
            notice = "(尚无检查点 —— 先运行一个任务)";
        } else {
            try {
                notice = ChangeDiff.summary(cwd, checkpoints);
            } catch (RuntimeException e) {
                notice = "(diff 失败: " + e.getMessage() + ")";
            }
        }
        if (!includeFull) {
            return SlashOutput.of(notice, notice);
        }
        String full;
        if (checkpoints == null) {
            full = "(尚无检查点 —— 先运行一个任务)";
        } else {
            try {
                full = a.isEmpty()
                        ? ChangeDiff.render(cwd, checkpoints)
                        : ChangeDiff.renderFile(cwd, checkpoints, a);
            } catch (RuntimeException e) {
                full = "[diff 失败] " + e.getMessage();
            }
        }
        return SlashOutput.of(full, notice);
    }

    /**
     * /theme 解析结果：{@code theme} 非 null 表示要切换到该主题，{@code output} 为双端提示。
     */
    public record ThemeResult(String theme, SlashOutput output) {
    }

    /**
     * /theme：查询/切换/未知参数统一：TUI 负责按 {@link ThemeResult#theme()} 更新调色板，
     * REPL 只打印提示；持久化统一走 {@link Cli#persistTheme(Path, String)}。
     */
    public static ThemeResult theme(Path cwd, String arg, String currentTheme, boolean tui) {
        String a = arg == null ? null : arg.strip();
        String name = Cli.normalizeTheme(a);
        if (name != null) {
            boolean saved = Cli.persistTheme(cwd, name);
            String msg = tui
                    ? "已切换为 " + name + " 主题"
                            + (saved ? "、已保存到 settings.json" : "、保存失败(仅本进程有效)")
                    : "[已设置主题 " + name + "]"
                            + (saved ? " 已保存到 settings.json" : " 保存失败(仅本进程有效)");
            return new ThemeResult(name, SlashOutput.same(msg));
        }
        if (a == null || a.isEmpty()) {
            String msg = tui
                    ? "当前主题: " + currentTheme + "(/theme plain|default 切换)"
                    : "当前主题: " + currentTheme + "(可选 plain | default;TUI 内切换即时生效)";
            return new ThemeResult(null, SlashOutput.same(msg));
        }
        String msg = tui
                ? "未知主题: " + a + "(支持: plain | default)"
                : "[未知主题] " + a + "(支持: plain | default)";
        return new ThemeResult(null, SlashOutput.same(msg));
    }

    /** /doctor：静态自检项与参数校验双端共用；net 探测由各前端决定同步执行或后台线程。 */
    public record DoctorResult(java.util.List<Doctor.Item> items, boolean net, boolean argError,
            SlashOutput output) {
        /** items 为可变副本，供调用方按需追加连通性项后再渲染。 */
    }

    public static DoctorResult doctor(Path cwd, ChatProvider provider, ToolRegistry tools, String arg) {
        String sub = arg == null ? "" : arg.strip();
        java.util.List<Doctor.Item> items = new ArrayList<>(
                Cli.doctorItems(cwd, provider, Cli.connectedMcpServers(tools)));
        if (!sub.isEmpty() && !sub.equals("net")) {
            return new DoctorResult(items, false, true, SlashOutput.of(
                    "用法: /doctor(静态自检)/doctor net(追加端点连通性检查)",
                    "用法: /doctor(静态自检)/doctor net(追加端点连通性)"));
        }
        return new DoctorResult(items, sub.equals("net"), false,
                SlashOutput.of(Doctor.render(items), Cli.doctorNotice(items)));
    }

    /** /plan 切换 core：与 TUI 共用，bypass 互斥拒绝时不动 gate。 */
    public static String planToggle(PermissionGate gate, boolean now) {
        if (now && gate.isBypassAll()) {
            return "[--dangerously-skip-permissions 下不可用 plan 模式]";
        }
        gate.setPlanMode(now);
        return now ? "[plan 模式开:只读探索,不会修改文件]"
                : "[plan 模式关:可正常执行写操作]";
    }

    /** /plan：REPL/TUI 共用切换与 resume 模式提示（TUI 无 resume 禁用概念，传 true）。 */
    public static SlashOutput plan(PermissionGate gate, boolean planFeatures) {
        if (!planFeatures) {
            return SlashOutput.same("[/plan] resume 模式不支持 plan 切换;请用交互模式启动后再 /plan");
        }
        return SlashOutput.same(planToggle(gate, !gate.isPlanMode()));
    }

    /** /help 命令索引（TUI 消息区块形态）：命令名与别名由 {@link SlashCommands#ALL} 生成。 */
    public static String helpIndex() {
        StringBuilder sb = new StringBuilder("命令索引(详情见 README 命令表):");
        for (SlashCommands.Entry e : SlashCommands.ALL) {
            sb.append("\n  ").append(e.name());
            if (!e.aliases().isEmpty()) {
                sb.append(" (别名: ").append(String.join(", ", e.aliases())).append(")");
            }
        }
        sb.append("\nESC: 运行中取消当前轮;运行中直接输入文本即插话");
        sb.append("\n运行中仍可用: /goal status|pause|stop");
        return sb.toString();
    }

    /** /model：无参查询文案与目标模型名解析双端共用；状态重建仍由各前端编排。 */
    public record ModelResult(String target, SlashOutput output) {
    }

    public static ModelResult model(ChatProvider current, String arg) {
        String a = arg == null ? "" : arg.strip();
        if (a.isEmpty()) {
            String display = current.info().displayName();
            String full = "当前模型: " + display
                    + "\n用法: /model <模型名> 切换模型(会话与历史保留)"
                    + "\n提示: /compact 压缩上下文 | /init 初始化项目 | /theme 切换主题(两端可用并持久化)"
                    + "\n可用模型: claude-sonnet-4-6 / gpt-4o-mini";
            String notice = "当前模型: " + display + "(/model <name> 切换)";
            return new ModelResult(null, SlashOutput.of(full, notice));
        }
        return new ModelResult(a, SlashOutput.of("", ""));
    }

    /** /models 结果格式化：REPL 多行清单，TUI 单行逗号清单；空结果两端同文案。 */
    public static SlashOutput models(List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return SlashOutput.same("(端点未返回任何模型)");
        }
        StringBuilder full = new StringBuilder("可用模型(" + ids.size() + "):");
        for (String id : ids) {
            full.append("\n  ").append(id);
        }
        full.append("\n切换: /models <模型名>(等效 /model <模型名>)");
        String notice = "可用模型(" + ids.size() + "): " + String.join(", ", ids)
                + " — /models <名> 切换";
        return SlashOutput.of(full.toString(), notice);
    }

    private static SlashOutput summarizeFirstLine(String result, String suffix) {
        String[] lines = result.split("\n");
        if (lines.length <= 1) {
            return SlashOutput.same(result);
        }
        return SlashOutput.of(result, lines[0].strip() + suffix);
    }
}
