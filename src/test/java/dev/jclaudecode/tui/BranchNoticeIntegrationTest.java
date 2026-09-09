package dev.jclaudecode.tui;

import dev.jclaudecode.TestProvider;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.tool.PermissionGate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
}
