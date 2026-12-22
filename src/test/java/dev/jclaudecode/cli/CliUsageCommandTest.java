package dev.jclaudecode.cli;

import dev.jclaudecode.llm.UsageTracker;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.session.UsageLedger;
import dev.jclaudecode.session.UsageRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code /usage} 三档分派的守护测试（spike · workbuddy T1-23 借鉴）。
 *
 * <p>守的是"三站链路"的可见性：默认档读内存累计器、{@code --detail} 读转写里的逐调用
 * 原始记录、{@code --rebuild} 由原始记录重建派生视图。三者必须都能在终端问得出来 ——
 * 计量数据落盘了却没有任何入口可看，等于还是"退出即丢"。</p>
 *
 * <p>测试通过 {@code jcc.usage.dir} 把派生目录指到临时目录：走的是真实生产链路，
 * <b>但绝不碰真实 HOME</b>（与 {@code ProjectTrust} 的 {@code jcc.trust.file} 同口径）。</p>
 */
@ResourceLock(Resources.SYSTEM_PROPERTIES)
class CliUsageCommandTest {

    private static final long TS = 1_760_000_000_000L;

    @TempDir
    Path dir;

    @BeforeEach
    void redirectUsageDir() {
        System.setProperty(UsageLedger.USAGE_DIR_PROPERTY, dir.resolve("usage-root").toString());
    }

    @AfterEach
    void clearUsageDir() {
        System.clearProperty(UsageLedger.USAGE_DIR_PROPERTY);
    }

    private static UsageRecord rec(boolean measured, long in, long out) {
        return new UsageRecord(measured, in, out, -1, -1, "anthropic", "claude-x", TS);
    }

    private Session sessionWithTwoRecords() throws Exception {
        Session s = Session.open(dir.resolve("session.jsonl"));
        s.addUsage(rec(true, 100, 10));
        s.addUsage(rec(false, 200, 20));
        return s;
    }

    /** 默认档：摘要 + 原始记录条数 + 派生视图状态（未生成时明确给出口）。 */
    @Test
    void defaultModeReportsSummaryAndLedgerState() throws Exception {
        Session s = sessionWithTwoRecords();
        String out = Cli.handleUsage("", s, new UsageTracker(java.util.Map.of()), dir.resolve("proj"));

        assertTrue(out.contains("用量"), "应含累计器摘要");
        assertTrue(out.contains("2 条逐调用原始记录"), "应报出原始记录条数，实际: " + out);
        assertTrue(out.contains("派生视图未生成"), "未生成时应给出可操作出口，实际: " + out);
    }

    /** {@code --detail}：逐调用明细必须可读，且分列标注 m/e。 */
    @Test
    void detailModeListsEachTurn() throws Exception {
        Session s = sessionWithTwoRecords();
        String out = Cli.handleUsage("--detail", s, new UsageTracker(java.util.Map.of()), dir.resolve("proj"));

        assertTrue(out.contains("2 轮"), "应报出轮数，实际: " + out);
        assertTrue(out.contains("#1 m in=100 out=10"), "第一轮应为实测，实际: " + out);
        assertTrue(out.contains("#2 e in=200 out=20"), "第二轮应为估算，实际: " + out);
    }

    /** 无记录时给明确说明，而不是空串或异常。 */
    @Test
    void detailModeHandlesEmptySession() throws Exception {
        Session s = Session.open(dir.resolve("empty.jsonl"));
        String out = Cli.handleUsage("--detail", s, new UsageTracker(java.util.Map.of()), dir.resolve("proj"));
        assertTrue(out.contains("暂无逐调用用量记录"), "空会话应给明确说明，实际: " + out);
    }

    /** {@code --rebuild}：落盘派生视图，并在摘要里转为"已生成"。 */
    @Test
    void rebuildModeWritesLedgerAndSummaryNoticesIt() throws Exception {
        Session s = sessionWithTwoRecords();
        String rebuilt = Cli.handleUsage("--rebuild", s, new UsageTracker(java.util.Map.of()),
                dir.resolve("proj"));

        assertTrue(rebuilt.contains("已重建派生视图"), "应报重建成功，实际: " + rebuilt);
        assertTrue(rebuilt.contains("实测 1 轮 / 估算 1 轮"), "应分列报轮数，实际: " + rebuilt);
        assertTrue(java.nio.file.Files.isRegularFile(UsageLedger.fileFor(dir.resolve("proj"), s.sessionId())),
                "派生文件应已落盘");
    }

    /** 非法参数给用法，而不是静默当默认档。 */
    @Test
    void unknownArgumentPrintsUsage() throws Exception {
        Session s = sessionWithTwoRecords();
        String out = Cli.handleUsage("--nope", s, new UsageTracker(java.util.Map.of()), dir.resolve("proj"));
        assertTrue(out.contains("用法: /usage"), "未知参数应给用法，实际: " + out);
    }

    /** 派生视图按会话落文件：A 会话的视图不能被 B 会话的摘要当作自己的缓存。 */
    @Test
    void summaryReadsOnlyOwnSessionLedger() throws Exception {
        Path proj = dir.resolve("proj");
        Session a = Session.open(dir.resolve("a.jsonl"));
        a.addUsage(rec(true, 100, 10));
        Cli.handleUsage("--rebuild", a, new UsageTracker(java.util.Map.of()), proj);
        String outA = Cli.handleUsage("", a, new UsageTracker(java.util.Map.of()), proj);
        assertTrue(outA.contains("派生视图 a.json(源 1 条)"), "A 应看到自己的派生视图，实际: " + outA);

        Session b = Session.open(dir.resolve("b.jsonl"));
        b.addUsage(rec(false, 200, 20));
        String outB = Cli.handleUsage("", b, new UsageTracker(java.util.Map.of()), proj);
        assertTrue(outB.contains("派生视图未生成"), "B 不应把 A 的视图当自己的，实际: " + outB);
        assertFalse(outB.contains("a.json"), "B 摘要里不应出现 A 的文件名，实际: " + outB);
    }

    /** 未知 token(-1) 在明细里显示为 ?，不冒充 0。 */
    @Test
    void detailShowsUnknownTokensAsQuestionMark() throws Exception {
        Session s = Session.open(dir.resolve("unknown.jsonl"));
        s.addUsage(new UsageRecord(true, 10, 2, -1, 5, "anthropic", "claude-x", TS));
        String out = Cli.handleUsage("--detail", s, new UsageTracker(java.util.Map.of()), dir.resolve("proj"));
        assertTrue(out.contains("in=10 out=2"), "具体值应照原样显示，实际: " + out);
        assertTrue(out.contains("cache=?/5"), "未知缓存值应显示 ?，实际: " + out);
    }

    /** tracker 为 null 但会话有持久化记录时，不能一边说"尚无用量"一边报出明细条数。 */
    @Test
    void defaultModeWithPersistedRecordsButNoTrackerDoesNotClaimEmpty() throws Exception {
        Session s = sessionWithTwoRecords();
        String out = Cli.handleUsage("", s, null, dir.resolve("proj"));
        assertFalse(out.contains("尚无用量"), "已有持久化记录不应自称尚无用量，实际: " + out);
        assertTrue(out.contains("2 条逐调用用量记录"), "应说明从转写读到的记录数，实际: " + out);
        assertTrue(out.contains("2 条逐调用原始记录"), "应保留明细条数，实际: " + out);
        SlashOutput tui = SlashHandlers.usage(null, s, dir.resolve("proj"), "");
        assertFalse(tui.notice().contains("尚无用量"), "TUI notice 也不应自相矛盾: " + tui.notice());
        assertEquals("逐调用用量: 2 轮(详情见 REPL /usage --detail)", tui.notice());
    }

    /** --detail all 的 TUI notice 应指回带 all 的完整命令，而不是只提示 --detail。 */
    @Test
    void detailAllNoticePointsAtDetailAll() throws Exception {
        Session s = sessionWithTwoRecords();
        SlashOutput all = SlashHandlers.usage(new UsageTracker(java.util.Map.of()), s,
                dir.resolve("proj"), "--detail all");
        assertEquals("逐调用用量: 2 轮(详情见 REPL /usage --detail all)", all.notice());
    }

    /** TUI 共享入口返回单行 notice：detail 给轮数提示、非法参数给单行用法。 */
    @Test
    void sharedUsageHandlerReturnsSingleLineNoticesForTui() throws Exception {
        Session s = sessionWithTwoRecords();
        SlashOutput detail = SlashHandlers.usage(new UsageTracker(java.util.Map.of()), s,
                dir.resolve("proj"), "--detail");
        assertEquals("逐调用用量: 2 轮(详情见 REPL /usage --detail)", detail.notice());
        assertFalse(detail.notice().contains("\n"));
        SlashOutput bad = SlashHandlers.usage(new UsageTracker(java.util.Map.of()), s,
                dir.resolve("proj"), "--nope");
        assertEquals("用法: /usage [--detail [all] | --rebuild]", bad.notice());
        SlashOutput empty = SlashHandlers.usage(null, null, dir, "");
        assertEquals("(尚无用量 —— 先运行一个任务)", empty.notice());
    }
}
