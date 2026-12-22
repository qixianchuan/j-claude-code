package dev.jclaudecode.tui;

import dev.jclaudecode.TestPromptTrust;
import dev.jclaudecode.TestProvider;
import dev.jclaudecode.llm.AssistantTurn;
import dev.jclaudecode.llm.ChatProvider;
import dev.jclaudecode.llm.ProviderInfo;
import dev.jclaudecode.llm.TurnRequest;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.tool.PermissionGate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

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
        return app(new TestProvider(false));
    }

    private Fullscreen app(ChatProvider provider) throws Exception {
        return Fullscreen.forTest(provider, new dev.jclaudecode.tool.ToolRegistry(),
                PermissionGate.defaults(), Session.create(dir), dir, false, null);
    }

    @Test
    void helpBranchAppendsMultilineBlock() throws Exception {
        Fullscreen app = app();
        app.stateForTest().input = "/help";
        app.submit();

        assertTrue(app.stateForTest().notice.isEmpty(),
                "帮助改走消息区块后不应再占用 notice");
        String helpBlock = app.stateForTest().blocks.stream()
                .filter(b -> "帮助".equals(b.title()))
                .map(b -> String.join("\n", b.lines()))
                .findFirst()
                .orElse("");
        for (String name : dev.jclaudecode.cli.SlashCommands.names()) {
            assertTrue(helpBlock.contains(name),
                    "帮助区块应含规格命令 " + name + ": " + helpBlock);
        }
        assertTrue(helpBlock.contains("README"), "帮助区块应指引 README");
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

    // ===== R531 第 4 批复审:P1/P2 回归 =====

    @Test
    void restoreWithArgBeforeFirstTaskDegradesInsteadOfNpe() throws Exception {
        Fullscreen app = app();
        app.stateForTest().input = "/restore 1";
        app.submit();
        assertTrue(app.stateForTest().notice.contains("尚无检查点"),
                "首个任务前 /restore <n> 应给中文降级提示: " + app.stateForTest().notice);
        assertTrue(app.runningForTest(), "NPE 不应把 TUI 踢出");
    }

    @Test
    void compactBeforeFirstTaskDegradesInsteadOfNpe() throws Exception {
        assertTrue(noticeOf("/compact").contains("尚无上下文"),
                "首个任务前 /compact 应给中文降级提示");
    }

    @Test
    void diffWithPathInTuiExplainsOnlySummaryIsSupported() throws Exception {
        String notice = noticeOf("/diff README.md");
        assertTrue(notice.contains("仅支持 /diff 会话总览"),
                "TUI 应明确不支持单文件 diff: " + notice);
        assertTrue(notice.contains("REPL"), "应指路 REPL: " + notice);
    }

    @Test
    void trustConfirmIsRefusedWithoutShowingOriginal() throws Exception {
        assertTrue(noticeOf("/trust-hooks confirm").contains("REPL"),
                "TUI 不应盲确认 hooks");
        assertTrue(noticeOf("/trust-mcp confirm").contains("REPL"),
                "TUI 不应盲确认 MCP");
    }

    @Test
    void tasksWithExtraArgStillGoesToList() throws Exception {
        assertTrue(noticeOf("/tasks xyz").contains("暂无后台任务"),
                "/tasks <非 kill 参数> 应仍走列表,而不是报未知命令");
    }

    @Test
    void goalNewTargetRunsOffTheSubmitThread() throws Exception {
        BlockingProvider provider = new BlockingProvider();
        Fullscreen app = app(provider);
        app.stateForTest().input = "/goal 所有测试通过";
        Thread submitter = new Thread(app::submit, "test-goal-submit");
        try {
            submitter.start();
            submitter.join(1000);
            assertFalse(submitter.isAlive(), "submit 不应同步跑 goal 循环");
            assertTrue(provider.entered.await(2, TimeUnit.SECONDS), "goal 应启动后台轮次");
            assertTrue(app.stateForTest().busy, "goal 运行中应置 busy");
        } finally {
            provider.release.countDown();
            submitter.join(2000);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (app.stateForTest().busy && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
        }
    }

    @Test
    void inputEditingWorksWhileBusy() throws Exception {
        Fullscreen app = app();
        app.stateForTest().busy = true;
        app.insertText("插话");
        assertEquals("插话", app.stateForTest().input,
                "busy 时输入编辑不应被禁用(否则 steer 永远不可达)");
    }

    /**
     * R534 复审 P1:goal 由后台线程跑 runLoop 时 {@code state.busy} 恒为真。
     *
     * <p>此前 {@code submit()} 的 busy 分支一律拒绝斜杠命令,{@code /goal status|pause|stop}
     * 整组控制命令在目标运行期间不可达;而 ESC 只取消当前轮,{@code runLoop} 会立刻进
     * 下一轮 —— 用户除了等满迭代上限别无他法。这里用阻塞 provider 把"运行中"钉住,
     * 断言控制命令真的直达 handler。
     */
    @Test
    void goalControlCommandsRemainReachableWhileGoalRuns() throws Exception {
        BlockingProvider provider = new BlockingProvider();
        Fullscreen app = app(provider);
        app.stateForTest().input = "/goal 所有测试通过";
        app.submit();
        assertTrue(provider.entered.await(2, TimeUnit.SECONDS), "goal 应进入 provider");
        assertTrue(app.stateForTest().busy, "goal 运行中应置 busy");

        try {
            app.stateForTest().input = "/goal pause";
            app.submit();
            assertFalse(app.stateForTest().notice.contains("不执行斜杠命令"),
                    "运行中 /goal pause 不应被 busy 分支拒绝: " + app.stateForTest().notice);
            assertTrue(goalLines(app).contains("已暂停"),
                    "pause 应真正执行并回显: " + goalLines(app));

            app.stateForTest().input = "/goal status";
            app.submit();
            assertTrue(goalLines(app).contains("状态: PAUSED"),
                    "status 应看到刚设置的暂停态: " + goalLines(app));

            app.stateForTest().input = "/goal stop";
            app.submit();
            assertTrue(goalLines(app).contains("目标已停止"),
                    "stop 应真正执行并回显: " + goalLines(app));
            assertTrue(app.stateForTest().goalStatus.isEmpty(),
                    "stop 后状态栏 goal 段应清位: " + app.stateForTest().goalStatus);
        } finally {
            provider.release.countDown();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (app.stateForTest().busy && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
        }
    }

    /** 汇总 goal 输出块的正文(控制命令的回显通道)。 */
    private static String goalLines(Fullscreen app) {
        return app.stateForTest().blocks.stream()
                .filter(b -> "goal".equals(b.title()))
                .map(b -> String.join("\n", b.lines()))
                .collect(java.util.stream.Collectors.joining("\n"));
    }

    @Test
    void steerDuringBusyTaskIsSubmitted() throws Exception {
        BlockingProvider provider = new BlockingProvider();
        Fullscreen app = app(provider);
        app.stateForTest().input = "长任务";
        Thread submitter = new Thread(app::submit, "test-steer-submit");
        try {
            submitter.start();
            assertTrue(provider.entered.await(2, TimeUnit.SECONDS), "任务应进入 provider");
            app.stateForTest().input = "补充说明";
            app.submit();
            assertTrue(app.stateForTest().notice.contains("插话已提交"),
                    "busy 时普通文本应进 steer 邮箱: " + app.stateForTest().notice);
        } finally {
            provider.release.countDown();
            submitter.join(2000);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (app.stateForTest().busy && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
        }
    }

    @Test
    void slashCommandDuringBusyIsRejectedInsteadOfSteered() throws Exception {
        Fullscreen app = app();
        app.stateForTest().busy = true;
        app.stateForTest().input = "/status";
        app.submit();
        assertTrue(app.stateForTest().notice.contains("不执行斜杠命令"),
                "busy 时斜杠命令应明确拒绝,不能当插话发给模型: " + app.stateForTest().notice);
    }

    @Test
    void pausedGoalInputRunsAsPlainConversation() throws Exception {
        // R532 复审:goal 处于 PAUSED(无 runLoop 在跑)时,输入不可能是“插话”,
        // 实际会起一轮普通对话。旧文案写“输入将作为插话注入下一轮”,与行为不符。
        BlockingProvider provider = new BlockingProvider();
        Fullscreen app = app(provider);
        app.stateForTest().input = "/goal 所有测试通过";
        app.submit();
        assertTrue(provider.entered.await(2, TimeUnit.SECONDS), "goal 应进入 provider");

        // 伪造“两轮之间”(pause/stop 是同步快路径,生产路径由 busy=false 保证可达)
        app.stateForTest().busy = false;
        app.stateForTest().input = "/goal pause";
        app.submit();
        provider.release.countDown();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (app.stateForTest().busy && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }

        app.stateForTest().input = "普通问题";
        app.submit();
        assertTrue(app.stateForTest().notice.contains("普通对话"),
                "paused goal 下的输入应按普通对话执行并如实提示: " + app.stateForTest().notice);

        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (app.stateForTest().busy && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        app.stateForTest().input = "/goal stop";
        app.submit();
    }

    @Test
    void customSlashCommandExpandsInTui() throws Exception {
        CountingProvider provider = new CountingProvider();
        Fullscreen app = app(provider);
        Path cmdDir = Files.createDirectories(dir.resolve(".jclaudecode").resolve("commands"));
        Files.writeString(cmdDir.resolve("hello.md"), "自定义命令正文");

        Path trustFile = dir.resolve("test-trust.json");
        String previousTrust = TestPromptTrust.install(trustFile);
        TestPromptTrust.trust(dir, trustFile);
        app.stateForTest().input = "/hello 参数";
        app.submit();
        TestPromptTrust.restore(previousTrust);

        assertTrue(provider.called.await(2, TimeUnit.SECONDS),
                "TUI 自定义命令应展开并启动一轮");
        assertTrue(provider.calls.get() > 0, "provider 应被调用");
        assertFalse(app.stateForTest().notice.contains("未知命令"),
                "自定义命令不应被未知命令兜底拦截: " + app.stateForTest().notice);
    }

    /** 只计数、不阻塞的 provider,用 latch 提供跨线程可见性。 */
    private static final class CountingProvider implements ChatProvider {
        final CountDownLatch called = new CountDownLatch(1);
        final AtomicInteger calls = new AtomicInteger();

        @Override
        public ProviderInfo info() {
            return new ProviderInfo("test", "test", "test-model");
        }

        @Override
        public AssistantTurn stream(TurnRequest request, ChatProvider.Listener listener) {
            calls.incrementAndGet();
            called.countDown();
            return new AssistantTurn(List.of(new ContentBlock.Text("完成")), "end_turn");
        }
    }

    /** 阻塞到 release 的 provider:证明 /goal 新目标不在 submit 线程同步跑 runLoop。 */
    private static final class BlockingProvider implements ChatProvider {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);

        @Override
        public ProviderInfo info() {
            return new ProviderInfo("test", "test", "test-model");
        }

        @Override
        public AssistantTurn stream(TurnRequest request, ChatProvider.Listener listener)
                throws IOException {
            entered.countDown();
            try {
                release.await(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return new AssistantTurn(List.of(new ContentBlock.Text("完成")), "end_turn");
        }
    }
}
