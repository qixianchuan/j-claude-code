package dev.jclaudecode.cli;

import dev.jclaudecode.mcp.McpClient;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.tool.BackgroundTasks;
import dev.jclaudecode.tool.ToolRegistry;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

/**
 * 斜杠命令共享 handler（§2.8 第二阶段）：把原先散在 REPL {@code Cli.runRepl} 与 TUI
 * {@code Fullscreen.hXxx} 里的参数解析、副作用和单行摘要合并为同一实现，返回
 * {@link SlashOutput}，两端只选自己的输出槽渲染。
 *
 * <p>本批先收口 6 条已有公共纯函数的命令：{@code /tasks}、{@code /sessions}、
 * {@code /cleanup}、{@code /export}、{@code /audit}、{@code /mcp}。
 */
public final class SlashHandlers {

    private SlashHandlers() {
    }

    /** /tasks：无参或非 kill 参数=后台任务列表；{@code kill <编号>}=终止任务。 */
    public static SlashOutput tasks(Path cwd, String arg) {
        String a = arg == null ? "" : arg.strip();
        if (a.startsWith("kill")) {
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

    private static SlashOutput summarizeFirstLine(String result, String suffix) {
        String[] lines = result.split("\n");
        if (lines.length <= 1) {
            return SlashOutput.same(result);
        }
        return SlashOutput.of(result, lines[0].strip() + suffix);
    }
}