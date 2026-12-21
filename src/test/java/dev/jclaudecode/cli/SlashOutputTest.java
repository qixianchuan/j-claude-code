package dev.jclaudecode.cli;

import dev.jclaudecode.TestProvider;
import dev.jclaudecode.llm.UsageTracker;
import dev.jclaudecode.model.Message;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.tool.Checkpoints;
import dev.jclaudecode.tool.PermissionGate;
import dev.jclaudecode.tool.TodoStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 43 批（§2.8 第二阶段）：斜杠命令输出槽与共享 handler。
 *
 * <p>钉住：
 * - {@link SlashOutput} 的 full/notice 双槽位语义、单行化/截断与 printFull；
 * - {@link SlashHandlers} 对 /sessions、/cleanup、/audit、/mcp 的多行摘要压缩；
 * - /tasks、/export 的参数处理、错误包装与双端输出槽一致性。
 */
class SlashOutputTest {

    @TempDir
    Path dir;

    @Test
    void outputSlotsKeepFullAndNoticeIndependent() {
        SlashOutput same = SlashOutput.same("单行结果");
        assertEquals("单行结果", same.full());
        assertEquals("单行结果", same.notice());

        SlashOutput split = SlashOutput.of("第一行\n第二行", "第一行(摘要)");
        assertEquals("第一行\n第二行", split.full());
        assertEquals("第一行(摘要)", split.notice());

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        split.printFull(new PrintStream(bytes, true, StandardCharsets.UTF_8));
        assertTrue(bytes.toString(StandardCharsets.UTF_8).contains("第一行\n第二行"));
        assertEquals("", SlashOutput.of(null, null).full());
        assertEquals("", SlashOutput.of(null, null).notice());
    }

    @Test
    void firstLineSkipsBlankLinesAndShortTextTruncates() {
        assertEquals("", SlashOutput.firstLine(null));
        assertEquals("", SlashOutput.firstLine("\n  \n"));
        assertEquals("首行", SlashOutput.firstLine("\n  首行  \n第二行"));
        assertEquals("a b", SlashOutput.shortText("a\nb", 10));
        String cut = SlashOutput.shortText("x".repeat(45), 40);
        assertTrue(cut.endsWith("…"), cut);
        assertEquals(41, cut.length(), "40 字符 + 省略号");
    }

    @Test
    void sessionsNoticeShowsFirstConversationAndFullKeepsAllLines() {
        String multi = "最近会话(本项目,最多 10,共 2 条):\n  abcdef12 支付接口 2026-12-17\n  bbbbbbbb 另一个会话";
        SlashOutput out = SlashHandlers.sessionsFromResult(multi);
        assertEquals(multi, out.full());
        assertTrue(out.notice().contains("最近会话"), out.notice());
        assertTrue(out.notice().contains("首条: abcdef12"), out.notice());
        assertTrue(out.notice().contains("(完整列表见 REPL /sessions)"), out.notice());
        assertFalse(out.notice().contains("\n"), "notice 必须是单行: " + out.notice());

        SlashOutput single = SlashHandlers.sessionsFromResult("[/sessions] 本项目暂无会话");
        assertEquals(single.full(), single.notice());
    }

    @Test
    void cleanupHintOnlyAppearsForReadOnlyReportWithZombies() {
        String readOnly = "[/cleanup] 扫描 1 个项目目录:保留 0、新鲜度保护 0、可清理 1\n"
                + "(只读报告,未删任何东西。判据:...)\n确认后执行:/cleanup apply";
        SlashOutput ro = SlashHandlers.cleanupFromResult(readOnly);
        assertEquals(readOnly, ro.full());
        assertTrue(ro.notice().contains("可清理 1"), ro.notice());
        assertTrue(ro.notice().contains("(确认后执行 /cleanup apply)"), ro.notice());

        String applied = "[/cleanup] 扫描 1 个项目目录:保留 0、新鲜度保护 0、可清理 1\n已删除 1 个目录";
        SlashOutput done = SlashHandlers.cleanupFromResult(applied);
        assertFalse(done.notice().contains("确认后执行"), "apply 结果不应再提示 apply: " + done.notice());

        SlashOutput single = SlashHandlers.cleanupFromResult("[/cleanup] 扫描 1 个项目目录:保留 1、新鲜度保护 0、可清理 0\n无需清理。");
        assertTrue(single.notice().contains("保留 1"), single.notice());
    }

    @Test
    void auditAndMcpSummarizeFirstLineWithRepoSuffix() throws Exception {
        SlashOutput auditSingle = SlashHandlers.audit("", dir.resolve("missing.jsonl"));
        assertEquals(auditSingle.full(), auditSingle.notice());

        Path audit = dir.resolve("audit.jsonl");
        Files.writeString(audit, "{\"tool\":\"Bash\",\"verdict\":\"ASK\"}\n"
                + "{\"tool\":\"Read\",\"verdict\":\"DENIED\"}\n");
        SlashOutput auditMulti = SlashHandlers.audit("", audit);
        assertTrue(auditMulti.full().contains("最近 2 条"), auditMulti.full());
        assertTrue(auditMulti.full().contains("DENIED"), "full 应保留明细: " + auditMulti.full());
        assertTrue(auditMulti.notice().startsWith("[/audit] 最近 2 条"), auditMulti.notice());
        assertTrue(auditMulti.notice().endsWith("(全文见 REPL /audit)"), auditMulti.notice());

        SlashOutput mcpNull = SlashHandlers.mcp(null, null);
        assertTrue(mcpNull.notice().contains("未连接任何 MCP"), mcpNull.notice());
        assertEquals(mcpNull.full(), mcpNull.notice());

        SlashOutput mcpMulti = SlashHandlers.mcpFromResult("[/mcp] 已连接 1 个 server:\n  remote");
        assertTrue(mcpMulti.full().contains("remote"), mcpMulti.full());
        assertTrue(mcpMulti.notice().endsWith("(详情见 REPL /mcp)"), mcpMulti.notice());
        assertFalse(mcpMulti.notice().contains("\n"), "MCP notice 必须单行");
    }

    @Test
    void tasksSharesKillParsingAndNoticeSummary() throws Exception {
        SlashOutput empty = SlashHandlers.tasks(dir, "");
        assertTrue(empty.notice().contains("暂无后台任务"), empty.notice());
        assertEquals(empty.full(), empty.notice());

        SlashOutput badKill = SlashHandlers.tasks(dir, "kill abc");
        assertEquals("[/tasks] 用法: /tasks kill <编号>", badKill.full());
        assertEquals(badKill.full(), badKill.notice());

        SlashOutput noNumber = SlashHandlers.tasks(dir, "kill");
        assertEquals("[/tasks] 用法: /tasks kill <编号>", noNumber.full());

        SlashOutput killer = SlashHandlers.tasks(dir, "killer");
        assertTrue(killer.notice().contains("暂无后台任务"),
                "非 kill 词应按列表处理: " + killer.notice());
    }

    @Test
    void exportKeepsByteCountForReplAndPathOnlyForTui() throws Exception {
        Session session = Session.open(dir.resolve("session.jsonl"));
        session.add(Message.userText("导出测试"));

        SlashOutput ok = SlashHandlers.export(session, dir, "out.md");
        assertTrue(ok.full().startsWith("已导出: "), ok.full());
        assertTrue(ok.full().contains("字节"), "REPL 槽应含字节数: " + ok.full());
        assertTrue(ok.notice().startsWith("已导出: "), ok.notice());
        assertFalse(ok.notice().contains("字节"), "TUI 槽保持纯路径: " + ok.notice());

        SlashOutput bad = SlashHandlers.export(session, dir, "bad\u0000name.md");
        assertTrue(bad.full().startsWith("[导出失败] "), bad.full());
        assertTrue(bad.notice().startsWith("导出失败: "), bad.notice());
    }

    @Test
    void historyUsageAndModeShareOutputSlots() {
        InputHistory history = new InputHistory(dir.resolve("history"));
        SlashOutput empty = SlashHandlers.history(history);
        assertEquals("[暂无历史记录]", empty.full());
        assertEquals("(暂无历史记录)", empty.notice());

        history.append("第一条");
        history.append("第二条");
        SlashOutput filled = SlashHandlers.history(history);
        assertTrue(filled.full().contains("最近 2 条输入(时间正序):"), filled.full());
        assertTrue(filled.full().contains("  1. 第一条"), filled.full());
        assertTrue(filled.notice().contains("最近 2 条(末 5):"), filled.notice());
        assertTrue(filled.notice().contains("[1] 第一条"), filled.notice());
        assertFalse(filled.notice().contains("\n"), "history notice 必须单行");

        UsageTracker tracker = new UsageTracker(Map.of());
        tracker.addEstimated(120, 80);
        SlashOutput usage = SlashHandlers.usage(tracker);
        assertEquals(tracker.summary(), usage.full());
        assertEquals(Cli.usageNotice(tracker), usage.notice());
        assertTrue(usage.full().contains("模型调用 1 次"), usage.full());
        assertTrue(usage.notice().contains("用量:"), usage.notice());
        assertEquals("(尚无用量 —— 先运行一个任务)", SlashHandlers.usage(null).notice());

        PermissionGate gate = PermissionGate.defaults();
        SlashOutput changed = SlashHandlers.mode(gate, "acceptEdits");
        assertEquals(changed.full(), changed.notice());
        assertTrue(changed.notice().contains("acceptEdits"), changed.notice());
        assertEquals("acceptEdits", gate.modeName());
        SlashOutput current = SlashHandlers.mode(gate, null);
        assertTrue(current.full().contains("当前权限模式: acceptEdits"), current.full());
    }

    @Test
    void todoSharesFullAndSingleLineNoticeViews() throws Exception {
        SlashOutput empty = SlashHandlers.todo(dir);
        assertTrue(empty.full().contains("把长任务拆成条目"), empty.full());
        assertEquals("(任务清单为空;模型可用 Todo 工具拆条目)", empty.notice());

        TodoStore store = new TodoStore(dir);
        store.add("任务一");
        store.add("任务二");
        store.add("任务三");
        store.add("任务四");
        store.update(1, TodoStore.Status.IN_PROGRESS, null);
        store.update(2, TodoStore.Status.COMPLETED, null);
        SlashOutput four = SlashHandlers.todo(dir);
        assertTrue(four.full().contains("#1 [~] 任务一"), four.full());
        assertTrue(four.full().contains("共 4 项,已完成 1"), four.full());
        assertTrue(four.notice().contains("#1[~] 任务一"), four.notice());
        assertTrue(four.notice().contains("…(共 4 项)"), four.notice());
        assertFalse(four.notice().contains("\n"), "todo notice 必须单行");
    }

    @Test
    void effortReturnsSingleLineResult() {
        SlashOutput show = SlashHandlers.effort("", "claude-x");
        assertEquals(show.full(), show.notice());
        assertTrue(show.full().contains("推理强度:"), show.full());

        SlashOutput bad = SlashHandlers.effort("ultra", "gpt-5");
        assertEquals(bad.full(), bad.notice());
        assertTrue(bad.full().contains("推理强度只能是"), bad.full());
    }

    @Test
    void trustHandlersEnforceTwoStepAndSingleLineNotice() throws Exception {
        Path settings = dir.resolve(".jclaudecode").resolve("settings.json");
        Files.createDirectories(settings.getParent());
        Files.writeString(settings, "{\"hooks\":{\"SessionStart\":[{\"command\":\"echo hi\"}]}}");
        Path trust = dir.resolve("trust.json");

        SlashOutput preview = SlashHandlers.trustHooks(dir, "/trust-hooks", true, trust);
        assertTrue(preview.full().contains("尚未授权"), preview.full());
        assertTrue(preview.full().contains("echo hi"), preview.full());
        assertTrue(preview.notice().endsWith("(hooks 原文见 REPL 的 /trust-hooks 输出)"),
                preview.notice());
        assertFalse(preview.notice().contains("\n"), "trust preview notice 必须单行");
        assertFalse(Files.exists(trust), "预览不得写台账");

        SlashOutput refused = SlashHandlers.trustHooks(dir, "/trust-hooks confirm", false, trust);
        assertEquals("TUI 不展示授权原文,未执行 confirm;请到 REPL 执行 /trust-hooks confirm",
                refused.notice());
        assertEquals(refused.full(), refused.notice());
        assertFalse(Files.exists(trust), "TUI 盲 confirm 不得写台账");

        SlashOutput confirmed = SlashHandlers.trustHooks(dir, "/trust-hooks confirm", true, trust);
        assertTrue(confirmed.full().contains("已信任"), confirmed.full());
        assertTrue(Files.isRegularFile(trust), "confirm 后应写台账");

        SlashOutput mcpRefused = SlashHandlers.trustMcp(dir, "/trust-mcp confirm", false, trust);
        assertTrue(mcpRefused.notice().contains("/trust-mcp confirm"), mcpRefused.notice());
        SlashOutput mcpMissing = SlashHandlers.trustMcp(dir, "/trust-mcp", true, trust);
        assertTrue(mcpMissing.full().contains("无需授权"), mcpMissing.full());
        assertEquals(mcpMissing.full(), mcpMissing.notice());
    }

    @Test
    void restoreHandlesNullMissingAndUsageErrors() {
        SlashOutput none = SlashHandlers.restore(null, "");
        assertEquals("(尚无检查点 —— 先运行一个任务)", none.notice());

        Checkpoints cp = new Checkpoints(dir);
        SlashOutput listing = SlashHandlers.restore(cp, "");
        assertEquals(listing.full(), listing.notice());
        assertTrue(listing.notice().contains("暂无文件检查点"), listing.notice());

        SlashOutput bad = SlashHandlers.restore(cp, "abc");
        assertEquals("[用法] /restore(列出检查点)或 /restore <编号>", bad.full());
        assertEquals("用法: /restore(列出检查点)或 /restore <编号>", bad.notice());

        SlashOutput missing = SlashHandlers.restore(cp, "99");
        assertTrue(missing.full().startsWith("[恢复失败] "), missing.full());
        assertTrue(missing.notice().startsWith("恢复失败: "), missing.notice());
    }

    @Test
    void clearAndRewindKeepReplAndTuiWording() throws Exception {
        Session session = Session.open(dir.resolve("session.jsonl"));
        SlashOutput empty = SlashHandlers.rewind(session, "");
        assertEquals(empty.full(), empty.notice());
        assertTrue(empty.notice().contains("无可回退"), empty.notice());

        SlashOutput bad = SlashHandlers.rewind(session, "abc");
        assertTrue(bad.full().startsWith("[用法] /rewind"), bad.full());
        assertTrue(bad.notice().startsWith("用法: /rewind"), bad.notice());
        SlashOutput zero = SlashHandlers.rewind(session, "0");
        assertEquals("[N 必须为正整数]", zero.full());
        assertEquals("N 必须为正整数", zero.notice());

        session.add(Message.userText("第一问"));
        SlashOutput rewind = SlashHandlers.rewind(session, "1");
        assertTrue(rewind.full().contains("已回退 1 轮"), rewind.full());
        assertTrue(rewind.notice().startsWith("("), rewind.notice());
        assertEquals(0, session.messages().size());

        session.add(Message.userText("清空前"));
        SlashOutput clear = SlashHandlers.clear(session);
        assertTrue(clear.full().contains("历史压缩点已丢弃"), clear.full());
        assertTrue(clear.full().contains("用量记录保留"), clear.full());
        assertTrue(clear.notice().contains("会话已清空"), clear.notice());
        assertTrue(clear.notice().contains("用量记录保留"), clear.notice());
        assertFalse(clear.notice().contains("历史压缩点"), "TUI 文案保持简短");
        assertEquals(0, session.messages().size());
    }

    @Test
    void compactWithoutLoopGivesDegradedNotice() {
        SlashOutput none = SlashHandlers.compact(null, null);
        assertEquals("(尚无上下文可压缩 —— 先运行一个任务)", none.notice());
        assertEquals(none.full(), none.notice());
    }

    @Test
    void statusProvidesReplFullAndTuiNotice() throws Exception {
        Session session = Session.open(dir.resolve("status.jsonl"));
        SlashOutput st = SlashHandlers.status(new TestProvider(false), session,
                PermissionGate.defaults(), true, "default", "目标进行中");
        assertTrue(st.full().startsWith("[status]\n  provider/model: "), st.full());
        assertTrue(st.full().contains("\n  permission mode: "), st.full());
        assertTrue(st.full().contains("\n  goal: 目标进行中"), st.full());
        assertTrue(st.notice().contains("provider/model: "), st.notice());
        assertTrue(st.notice().contains("  ;  "), st.notice());
        assertFalse(st.notice().contains("\n"), "status notice 必须单行");

        SlashOutput noGoal = SlashHandlers.status(new TestProvider(false), session,
                PermissionGate.defaults(), false, "plain", null);
        assertFalse(noGoal.full().contains("\n  goal: "), noGoal.full());
        assertTrue(noGoal.full().contains("plan 特性未启用"), noGoal.full());
        assertTrue(noGoal.notice().contains("theme: plain"), noGoal.notice());
    }

    @Test
    void initCapturesOutputIntoFullAndBracketedNotice() {
        SlashOutput first = SlashHandlers.init(dir);
        assertTrue(first.full().startsWith("[/init] 已就绪 "), first.full());
        assertTrue(first.full().contains("已创建"), first.full());
        assertTrue(Files.exists(dir.resolve(".jclaudecode").resolve("settings.json")),
                "/init 应创建 settings.json");
        assertTrue(first.notice().startsWith("[") && first.notice().endsWith("]"),
                first.notice());
        assertTrue(first.notice().contains("; "), "多行输出应压成单行: " + first.notice());
        assertFalse(first.notice().contains("\n"), "init notice 必须单行");

        SlashOutput second = SlashHandlers.init(dir);
        assertTrue(second.full().contains("已存在,跳过"), second.full());
    }

    @Test
    void diffSharesSlotsAndAvoidsFullWorkForTui() {
        SlashOutput none = SlashHandlers.diff(dir, null, "", true);
        assertEquals("(尚无检查点 —— 先运行一个任务)", none.full());
        assertEquals("(尚无检查点 —— 先运行一个任务)", none.notice());

        Checkpoints cp = new Checkpoints(dir);
        SlashOutput repl = SlashHandlers.diff(dir, cp, "", true);
        assertTrue(repl.full().contains("本会话还没有可对照的文件变更"), repl.full());
        assertEquals("本会话无文件变更", repl.notice());

        SlashOutput tui = SlashHandlers.diff(dir, cp, "", false);
        assertEquals(tui.notice(), tui.full(), "TUI 模式不计算全文时 full 回落为 notice");

        SlashOutput target = SlashHandlers.diff(dir, cp, "a.txt", true);
        assertTrue(target.full().contains("本会话没有改过"), target.full());
        assertTrue(target.notice().contains("TUI 仅支持 /diff 会话总览"), target.notice());
        assertTrue(target.notice().contains("/diff a.txt"), target.notice());

        SlashOutput tuiTarget = SlashHandlers.diff(dir, cp, "a.txt", false);
        assertTrue(tuiTarget.notice().contains("TUI 仅支持 /diff 会话总览"), tuiTarget.notice());
        assertEquals(tuiTarget.notice(), tuiTarget.full());
    }

    @Test
    void helpIndexListsEveryCommandAndAliasWithoutToolSearch() {
        String index = SlashHandlers.helpIndex();
        assertTrue(index.startsWith("命令索引(详情见 README 命令表):"));
        for (SlashCommands.Entry e : SlashCommands.ALL) {
            assertTrue(index.contains("\n  " + e.name()), "缺命令: " + e.name());
            for (String alias : e.aliases()) {
                assertTrue(index.contains(alias), "缺别名: " + alias);
            }
        }
        assertTrue(index.contains("运行中仍可用: /goal status|pause|stop"));
        assertTrue(index.contains("ESC: 运行中取消当前轮"));
        assertFalse(index.contains("ToolSearch"), "TUI 帮助不应出现 ToolSearch");
    }

    @Test
    void modelSharesUsageAndBlankParsingAcrossFrontends() {
        var p = new TestProvider(false);
        String display = p.info().displayName();
        SlashHandlers.ModelResult none = SlashHandlers.model(p, null);
        assertEquals(null, none.target());
        assertTrue(none.output().full().startsWith("当前模型: " + display + "\n"),
                none.output().full());
        assertTrue(none.output().full().contains("可用模型: claude-sonnet-4-6 / gpt-4o-mini"));
        assertEquals("当前模型: " + display + "(/model <name> 切换)", none.output().notice());
        assertFalse(none.output().notice().contains("\n"));

        SlashHandlers.ModelResult blank = SlashHandlers.model(p, "   ");
        assertEquals(null, blank.target());
        assertEquals(none.output().full(), blank.output().full());

        SlashHandlers.ModelResult target = SlashHandlers.model(p, " gpt-4o-mini ");
        assertEquals("gpt-4o-mini", target.target());
        assertEquals("", target.output().full());
        assertEquals("", target.output().notice());
    }

    @Test
    void planSharesToggleTextAndResumeHint() {
        PermissionGate gate = PermissionGate.defaults();
        SlashOutput resume = SlashHandlers.plan(gate, false);
        assertEquals("[/plan] resume 模式不支持 plan 切换;请用交互模式启动后再 /plan", resume.full());
        assertEquals(resume.full(), resume.notice());
        assertFalse(gate.isPlanMode(), "resume 模式不切换 gate");

        SlashOutput on = SlashHandlers.plan(gate, true);
        assertEquals("[plan 模式开:只读探索,不会修改文件]", on.full());
        assertTrue(gate.isPlanMode());
        SlashOutput off = SlashHandlers.plan(gate, true);
        assertEquals("[plan 模式关:可正常执行写操作]", off.full());
        assertFalse(gate.isPlanMode());
        assertEquals(off.full(), off.notice());
    }

    @Test
    void doctorSharesStaticItemsAndUsageSlots() {
        var provider = new TestProvider(false);
        var tools = Cli.defaultTools();
        SlashHandlers.DoctorResult plain = SlashHandlers.doctor(dir, provider, tools, "");
        assertFalse(plain.net());
        assertFalse(plain.argError());
        assertFalse(plain.items().isEmpty(), "静态自检应返回项目");
        assertEquals(Doctor.render(plain.items()), plain.output().full());
        assertEquals(Cli.doctorNotice(plain.items()), plain.output().notice());

        SlashHandlers.DoctorResult net = SlashHandlers.doctor(dir, provider, tools, "net");
        assertTrue(net.net());
        assertFalse(net.argError());

        SlashHandlers.DoctorResult bad = SlashHandlers.doctor(dir, provider, tools, "bogus");
        assertTrue(bad.argError());
        assertFalse(bad.net());
        assertEquals("用法: /doctor(静态自检)/doctor net(追加端点连通性检查)", bad.output().full());
        assertEquals("用法: /doctor(静态自检)/doctor net(追加端点连通性)", bad.output().notice());
    }

    @Test
    void themeAndModelsShareFormattingAcrossFrontends() {
        SlashHandlers.ThemeResult tui = SlashHandlers.theme(dir, "plain", "default", true);
        assertEquals("plain", tui.theme());
        assertTrue(tui.output().notice().startsWith("已切换为 plain 主题"), tui.output().notice());
        assertEquals(tui.output().notice(), tui.output().full());

        SlashOutput replCurrent = SlashHandlers.theme(dir, null, "plain", false).output();
        assertTrue(replCurrent.full().contains("当前主题: plain"), replCurrent.full());
        SlashOutput replSet = SlashHandlers.theme(dir, "default", "plain", false).output();
        assertTrue(replSet.full().startsWith("[已设置主题 default]"), replSet.full());

        assertEquals("[未知主题] solarized(支持: plain | default)",
                SlashHandlers.theme(dir, "solarized", "plain", false).output().full());
        assertEquals("未知主题: solarized(支持: plain | default)",
                SlashHandlers.theme(dir, "solarized", "plain", true).output().full());
        assertEquals(null, SlashHandlers.theme(dir, null, "plain", true).theme());

        SlashOutput none = SlashHandlers.models(java.util.List.of());
        assertEquals("(端点未返回任何模型)", none.full());
        SlashOutput list = SlashHandlers.models(java.util.List.of("a", "b"));
        assertTrue(list.full().contains("可用模型(2):"), list.full());
        assertTrue(list.full().contains("\n  a\n  b"), list.full());
        assertTrue(list.notice().contains("a, b"), list.notice());
        assertFalse(list.notice().contains("\n"), "models notice 必须单行");
    }
}
