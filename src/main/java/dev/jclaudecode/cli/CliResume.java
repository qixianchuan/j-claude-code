package dev.jclaudecode.cli;

import dev.jclaudecode.llm.ChatProvider;
import dev.jclaudecode.loop.Approver;
import dev.jclaudecode.loop.ToolObserver;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.tool.Hooks;
import dev.jclaudecode.tool.PermissionGate;
import dev.jclaudecode.tool.ToolRegistry;
import dev.jclaudecode.tui.Tui;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

/**
 * `--resume` 会话装配（§2.8 拆分第三步：从 {@link Cli} 抽出）。
 *
 * <p>交互恢复与无头恢复共用 {@link #openResumedSession} 前置；路由判定
 * {@link Cli#resumeMode} 与路径解析仍保留在 {@link Cli} 供测试直接断言。
 */
final class CliResume {

    private CliResume() {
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
        Path transcriptFile = Cli.resolveSessionTranscript(sessionIdArg, cwd);
        // 路径可读(notes/75 D1):优先转相对路径;跨盘符退回绝对路径,不让展示逻辑阻断恢复
        String displayPath = Cli.displaySessionPath(cwd, transcriptFile);
        Session session = Session.resume(transcriptFile);
        int msgs = session.messages().size();
        int compacts = session.compactions().size();
        // 合并输出(notes/83 D1 + notes/90 D1):一行显示完整会话概况含天数
        long ageDays = Cli.sessionAgeDays(transcriptFile);
        System.err.println("[恢复] " + displayPath + ": " + msgs + " 条消息"
                + (compacts > 0 ? "(" + compacts + " 次压缩)" : "")
                + " 会话龄: " + ageDays + " 天");
        // 旧会话提示(notes/62 D1/D2 + notes/111 D1):阈值 JCC_SESSION_OLD_DAYS(默认30),<=0 禁用
        long oldDays = Cli.parseLongOr(System.getenv("JCC_SESSION_OLD_DAYS"), 30);
        if (oldDays > 0 && ageDays > oldDays) {
            System.err.println("[提示] 该会话较旧(超过 " + ageDays + " 天),建议 /compact 或新建会话");
        }
        // 目录一致性提示(notes/94 D2 + notes/139 D1):meta 记录的创建目录与当前目录不同时警告
        String cwdWarning = Cli.cwdMismatchWarning(session, Path.of(""));
        if (cwdWarning != null) {
            System.err.println(cwdWarning);
        }

        // 默认模型:--model 旗标优先,否则沿用会话 meta 记录的模型(notes/14 D3)
        String model = modelOverride;
        if (model == null || model.isBlank()) {
            String fromMeta = Cli.metaModelOf(session);
            if (fromMeta != null) {
                System.err.println("恢复会话模型: " + fromMeta);
                model = fromMeta;
            }
        }
        ChatProvider provider = Cli.providerForRun(model);
        System.err.println("对话模型: " + provider.info().displayName());
        return new ResumedSession(session, provider);
    }

    static int resumeSession(String sessionIdArg, Path cwd, ToolRegistry tools, PermissionGate gate,
            boolean bypass, String modelOverride, String systemPrompt,
            dev.jclaudecode.tool.Hooks sessionHooks) {
        try {
            ResumedSession resumed = openResumedSession(sessionIdArg, cwd, modelOverride);
            Session session = resumed.session();
            ChatProvider provider = resumed.provider();

            // 子代理工具(notes/323):resume 路径同样注册(tools 与 runRepl 共用同一 registry)
            // 批次 7 §2.13:复用会话级 Hooks
            Cli.registerTaskTool(tools, gate, cwd, provider, sessionHooks);

            boolean ansi = Tui.enabled(); // JCC_ANSI=0 / NO_COLOR 降级纯文本(notes/16 D4)
            PrintStream out0 = System.out;
            ToolObserver observer = new ToolObserver() {
                @Override
                public void onToolStart(String toolName, com.fasterxml.jackson.databind.JsonNode input) {
                    out0.println();
                    out0.println(Tui.toolLine(ansi, "⚙ " + toolName + " " + Tui.stripAnsi(Cli.summarize(input))));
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
            Approver approver = Cli.approverFor(bypass, reader);
            PrintStream out = System.out;
            try {
                // resume 路径无 plan 切换/审批(planFeatures=false,notes/33 D4)
                return Cli.runRepl(provider, tools, gate, approver, session, cwd, observer, systemPrompt,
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
    static int resumeHeadless(String sessionIdArg, String printPrompt, Path cwd, ToolRegistry tools,
            PermissionGate gate, boolean bypass, String modelOverride, String systemPrompt,
            String outputFormat, String jsonSchemaText, dev.jclaudecode.tool.Hooks sessionHooks) {
        try {
            ResumedSession resumed = openResumedSession(sessionIdArg, cwd, modelOverride);
            Session session = resumed.session();
            ChatProvider provider = resumed.provider();
            Cli.registerTaskTool(tools, gate, cwd, provider, sessionHooks);
            HeadlessOutput out = new HeadlessOutput(
                    outputFormat == null ? Cli.FORMAT_JSON : outputFormat, System.out,
                    session.sessionId(), provider.info().displayName(), Cli.toolNames(tools),
                    dev.jclaudecode.llm.UsageTracker.shared());
            return Cli.headless(Cli.newLoop(provider, tools, gate, Cli.approverFor(bypass, null),
                    session, cwd, out, systemPrompt, sessionHooks), printPrompt, out, jsonSchemaText);
        } catch (Exception e) {
            System.err.println("恢复失败: " + e.getMessage());
            return 1;
        }
    }

}
