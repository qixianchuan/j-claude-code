package dev.jclaudecode.cli;

import dev.jclaudecode.model.Message;
import dev.jclaudecode.session.Session;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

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
}