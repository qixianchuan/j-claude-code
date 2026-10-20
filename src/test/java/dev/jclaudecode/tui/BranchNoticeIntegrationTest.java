package dev.jclaudecode.tui;

import dev.jclaudecode.TestProvider;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.tool.PermissionGate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 分支集成测试(notes/275 G48/G26 解阻,round 338):经 forTest 测试工厂 + submit()
 * 直驱,断言 slashCommand 各分支把 notice 真正赋给 state(此前只测纯函数,分支本身
 * 无断言)。submit 路径不调 loop(),无需真实终端/reader——生产构造器传 null 即可。
 */
class BranchNoticeIntegrationTest {

    @TempDir
    Path dir;

    private Fullscreen app() throws Exception {
        return Fullscreen.forTest(new TestProvider(false), new dev.jclaudecode.tool.ToolRegistry(),
                PermissionGate.defaults(), Session.create(dir), dir, false, null);
    }

    @Test
    void helpBranchAssignsNotice() throws Exception {
        Fullscreen app = app();
        app.stateForTest().input = "/help";
        app.submit();
        String notice = app.stateForTest().notice;
        assertTrue(notice.contains("/quit") && notice.contains("README"),
                "/help 分支应把命令索引赋给 state.notice: " + notice);
        assertEquals(Fullscreen.helpNotice(), notice, "分支 notice 应与纯函数口径一致");
    }

    @Test
    void statusBranchAssignsNotice() throws Exception {
        Fullscreen app = app();
        app.stateForTest().input = "/status";
        app.submit();
        String notice = app.stateForTest().notice;
        assertTrue(notice.contains("  ;  "), "/status 分支应把状态一览赋给 state.notice: " + notice);
        assertTrue(notice.contains("provider/model: test / test-model"), "应含 provider/model 行: " + notice);
    }

    @Test
    void themeBranchAssignsNotice() throws Exception {
        Fullscreen app = app();
        app.stateForTest().input = "/theme";
        app.submit();
        String notice = app.stateForTest().notice;
        assertTrue(notice.contains("当前主题"), "/theme 分支应把当前主题赋给 state.notice: " + notice);
    }

    @Test
    void taskInputLandsInHistory(@org.junit.jupiter.api.io.TempDir java.nio.file.Path histDir) throws Exception {
        // G51(notes/284,round 348):TUI 任务输入经注入的 InputHistory 落盘,跨会话连续性
        java.nio.file.Path histFile = histDir.resolve("tui-history");
        Fullscreen app = Fullscreen.forTest(new TestProvider(false), new dev.jclaudecode.tool.ToolRegistry(),
                PermissionGate.defaults(), Session.create(dir), dir, false, null,
                new dev.jclaudecode.cli.InputHistory(histFile));
        app.stateForTest().input = "帮我看看项目结构";
        app.submit();
        assertEquals(java.util.List.of("帮我看看项目结构"),
                new dev.jclaudecode.cli.InputHistory(histFile).recent(10),
                "TUI 任务输入应落历史文件");
        // slash 命令不落历史(与 REPL 同口径:命令不是任务文本)
        app.stateForTest().input = "/status";
        app.submit();
        assertEquals(java.util.List.of("帮我看看项目结构"),
                new dev.jclaudecode.cli.InputHistory(histFile).recent(10),
                "slash 命令不应入历史");
        // 默认构造(旧签名)→ disabled:不落盘、不抛错
        Fullscreen legacy = app();
        legacy.stateForTest().input = "旧签名输入";
        legacy.submit();
        assertTrue(new dev.jclaudecode.cli.InputHistory(histDir.resolve("none")).recent(5).isEmpty());
    }

    // ===== R527 第 2 步:把分支覆盖从 3 个扩到 15 个 =====
    // 命令表拆分(notes/434)让每个 handler 成了可独立驱动的方法;这里用同一套
    // forTest + submit() 直驱,逐个钉住"分支真的执行了、notice 真的赋值了"。
    // 只挑**不依赖网络/长驻线程**的分支 —— 起线程的 /models、/goal、/doctor net 不在此列
    // (它们的行为由各自的集成测试守,混进来会让本类变慢且 flaky)。

    /** fresh app 上执行一条输入,返回 state.notice。 */
    private String noticeOf(String input) throws Exception {
        Fullscreen app = app();
        app.stateForTest().input = input;
        app.submit();
        return app.stateForTest().notice;
    }

    @Test
    void loopDependentBranchesDegradeInsteadOfNpe() throws Exception {
        // R517 修的就是这四个分支:loop 在首个任务前为 null,此前直接 NPE 崩掉整个 TUI。
        // 光读注释不算证据,逐个跑一遍。
        assertTrue(noticeOf("/usage").contains("尚无用量"), "/usage 应降级");
        assertTrue(noticeOf("/diff").contains("尚无检查点"), "/diff 应降级");
        assertTrue(noticeOf("/restore").contains("无检查点"), "/restore 应降级");
        assertTrue(noticeOf("/mcp").contains("未连接任何 MCP"), "/mcp 应降级");
    }

    @Test
    void localBranchesAssignNotice() throws Exception {
        assertTrue(noticeOf("/history").contains("暂无历史记录"), "/history 应给空历史提示");
        assertTrue(noticeOf("/todo").contains("任务清单为空"), "/todo 应给空清单提示");
        assertTrue(noticeOf("/clear").contains("会话已清空"), "/clear 应确认重置");
        // 不能只断言非空:submit() 会把 notice 置空,而未命中时会落到未知命令兜底(同样非空)。
        // 必须断言各分支特有的文案,才能区分"handler 真的执行了"与"兜底提示"。
        assertTrue(noticeOf("/tasks").contains("暂无后台任务"), "/tasks 应走任务列表分支");
        assertTrue(noticeOf("/effort").contains("推理强度:"), "/effort 应给当前强度");
        assertTrue(noticeOf("/mode").contains("当前权限模式:"), "/mode 应给当前模式");
        assertTrue(noticeOf("/plan").contains("[plan 模式"), "/plan 应给切换结果");
    }

    @Test
    void rewindValidatesArgumentBeforeTouchingSession() throws Exception {
        assertTrue(noticeOf("/rewind abc").contains("用法: /rewind"), "非数字应先给用法");
        assertTrue(noticeOf("/rewind 0").contains("N 必须为正整数"), "0 应被拒绝");
        assertTrue(noticeOf("/rewind").contains("无可回退"), "空会话应提示无内容可退");
    }

    @Test
    void exportWritesFileAndReportsPath() throws Exception {
        assertTrue(noticeOf("/export").contains("已导出:"), "/export 应报出导出路径");
    }

    @Test
    void unknownSlashCommandIsSurfacedNotSentToModel() throws Exception {
        assertTrue(noticeOf("/nope-xyz").contains("未知命令: /nope-xyz"),
                "未知斜杠命令必须被拦下提示,不能原样发给模型");
    }

    @Test
    void exitClearsInputWithoutStartingATurn() throws Exception {
        Fullscreen app = app();
        app.stateForTest().input = "/exit";
        app.submit();
        assertEquals("", app.stateForTest().input, "/exit 后输入应被清空");
        assertFalse(app.stateForTest().busy, "/exit 不应把会话置为 busy");
        // submit() 对任何斜杠输入都会清空 input;真正的分支证据是 running 被置 false,
        // 且没有落到未知命令兜底(兜底会写 notice)。
        assertEquals("", app.stateForTest().notice, "命中 /exit 时不应写兜底提示");
        assertFalse(app.runningForTest(), "/exit 应停止 TUI 循环");

        // /quit 是 /exit 的别名:必须与主名等价,不能靠兜底或 TUI 另写一份逻辑。
        Fullscreen alias = app();
        alias.stateForTest().input = "/quit";
        alias.submit();
        assertEquals("", alias.stateForTest().notice, "命中 /quit 别名时不应写兜底提示");
        assertFalse(alias.runningForTest(), "/quit 应与 /exit 等价");
    }
}
