package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 生命周期 hooks 执行器(notes/370,阶段十 G54):
 * matcher 匹配与阻断语义、stdin JSON 载荷、非零降级、非法正则、双层配置解析。
 * 进程执行经 {@link Hooks.ProcessStarter} 接缝注入(不真跑 shell;真实进程链路由
 * AgentLoopHooksTest 端到端覆盖)。
 */
class HooksTest {

    /** 记录一次 hook 调用的完整入参。 */
    private record Call(String command, String stdinJson) {
    }

    /** 按预定退出码/输出回放,并收集全部调用。 */
    private static final class ScriptedStarter implements Hooks.ProcessStarter {
        final List<Call> calls = new ArrayList<>();
        private final int exitCode;
        private final String stdout;
        private final String stderr;

        ScriptedStarter(int exitCode, String stderr) {
            this(exitCode, "", stderr);
        }

        ScriptedStarter(int exitCode, String stdout, String stderr) {
            this.exitCode = exitCode;
            this.stdout = stdout;
            this.stderr = stderr;
        }

        @Override
        public Hooks.Result start(String command, String stdinJson) {
            calls.add(new Call(command, stdinJson));
            return new Hooks.Result(exitCode, stdout, stderr);
        }
    }

    private static SettingsManager.HookRule rule(String matcher, String command) {
        return new SettingsManager.HookRule(matcher, command);
    }

    @Test
    void preToolUseBlocksOnExit2WithStderrReason() {
        ScriptedStarter starter = new ScriptedStarter(2, "禁止读取 .env");
        Hooks hooks = new Hooks(new SettingsManager.HooksSettings(
                new ArrayList<>(List.of(rule("Read", "guard"))), new ArrayList<>(), new ArrayList<>()),
                Path.of("cwd"), starter);

        Hooks.Block block = hooks.preToolUse("Read", JsonNodeFactory.instance.objectNode());

        assertNotNull(block, "exit 2 必须阻断");
        assertEquals("禁止读取 .env", block.reason(), "阻断理由来自 stderr");
        assertEquals(1, starter.calls.size());
    }

    @Test
    void preToolUseSkipsNonMatchingTools() {
        ScriptedStarter starter = new ScriptedStarter(2, "nope");
        Hooks hooks = new Hooks(new SettingsManager.HooksSettings(
                new ArrayList<>(List.of(rule("Write|Edit", "guard"))), new ArrayList<>(), new ArrayList<>()),
                Path.of("cwd"), starter);

        assertNull(hooks.preToolUse("Read", JsonNodeFactory.instance.objectNode()),
                "matcher 不匹配的工具不应触发 hook");
        assertEquals(0, starter.calls.size());
    }

    @Test
    void blankMatcherMatchesEverything() {
        ScriptedStarter starter = new ScriptedStarter(0, "");
        Hooks hooks = new Hooks(new SettingsManager.HooksSettings(
                new ArrayList<>(List.of(rule("", "audit"))), new ArrayList<>(), new ArrayList<>()),
                Path.of("cwd"), starter);

        assertNull(hooks.preToolUse("AnyTool", JsonNodeFactory.instance.objectNode()));
        assertEquals(1, starter.calls.size(), "空 matcher 匹配全部工具");
    }

    @Test
    void nonZeroNonTwoExitsWarnButDoNotBlock() {
        ScriptedStarter starter = new ScriptedStarter(1, "lint 失败");
        Hooks hooks = new Hooks(new SettingsManager.HooksSettings(
                new ArrayList<>(List.of(rule("Read", "lint"))), new ArrayList<>(), new ArrayList<>()),
                Path.of("cwd"), starter);

        assertNull(hooks.preToolUse("Read", JsonNodeFactory.instance.objectNode()),
                "exit 1 只是警告放行——只有 exit 2 有阻断语义");
        assertEquals(1, starter.calls.size());
    }

    @Test
    void invalidRegexIsTreatedAsNoMatch() {
        ScriptedStarter starter = new ScriptedStarter(2, "x");
        Hooks hooks = new Hooks(new SettingsManager.HooksSettings(
                new ArrayList<>(List.of(rule("Read[", "broken"))), new ArrayList<>(), new ArrayList<>()),
                Path.of("cwd"), starter);

        assertNull(hooks.preToolUse("Read", JsonNodeFactory.instance.objectNode()),
                "非法正则按不匹配处理,绝不误阻断");
        assertEquals(0, starter.calls.size());
    }

    /**
     * 批次 7 附录 A 发现 1:非法 matcher 的「编译 / 告警 / 负缓存」三步原先非原子。
     * 把 Hooks 改成跨 REPL/TUI/子代理共享实例后并发度提高,16 个线程同时首次遇到同一
     * 非法规则会各自告警一次(实测 11~15 次),与 R548「只告警一次」的注释承诺不符。
     * 这里捕获 stderr 做确定性断言:无论多少个线程并发,告警必须恰好 1 次。
     */
    @Test
    @ResourceLock(Resources.SYSTEM_ERR)
    void invalidMatcherWarnsExactlyOnceUnderConcurrency() throws Exception {
        ScriptedStarter starter = new ScriptedStarter(0, "");
        Hooks hooks = new Hooks(new SettingsManager.HooksSettings(
                new ArrayList<>(List.of(rule("[", "broken"))), new ArrayList<>(), new ArrayList<>()),
                Path.of("cwd"), starter);

        PrintStream original = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setErr(new PrintStream(captured, true, StandardCharsets.UTF_8));
        try {
            // 起跑门:让所有虚拟线程同时进入 matches(),否则先到的线程建好缓存后
            // 其余线程只会命中负缓存,竞态窗口根本撞不上(第一次写测试就踩了这个坑)。
            java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
            try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
                List<Future<?>> futures = new ArrayList<>();
                for (int i = 0; i < 32; i++) {
                    futures.add(pool.submit(() -> {
                        start.await();
                        return hooks.preToolUse("Read", JsonNodeFactory.instance.objectNode());
                    }));
                }
                start.countDown();
                for (Future<?> f : futures) {
                    f.get(10, TimeUnit.SECONDS);
                }
            }
        } finally {
            System.setErr(original);
        }

        String stderr = captured.toString(StandardCharsets.UTF_8);
        int warnings = 0;
        int idx = 0;
        while ((idx = stderr.indexOf("不是合法正则", idx)) >= 0) {
            warnings++;
            idx += "不是合法正则".length();
        }
        assertEquals(1, warnings, "并发下非法 matcher 只应告警一次,实际 stderr = " + stderr);
        assertEquals(0, starter.calls.size(), "非法 matcher 必须按不匹配处理,不执行 hook");
    }

    @Test
    void stdinCarriesEventToolInputCwd() throws Exception {
        ScriptedStarter starter = new ScriptedStarter(0, "");
        Hooks hooks = new Hooks(new SettingsManager.HooksSettings(
                new ArrayList<>(List.of(rule("Read", "audit"))), new ArrayList<>(), new ArrayList<>()),
                Path.of("proj"), starter);
        ObjectNode input = JsonNodeFactory.instance.objectNode().put("file_path", "a.txt");

        hooks.preToolUse("Read", input);

        ObjectNode json = (ObjectNode) new ObjectMapper().readTree(starter.calls.get(0).stdinJson());
        // R548:事件名统一在 hook_event_name(与 Claude Code 同字段名,便于现成脚本直接迁移)
        assertEquals("PreToolUse", json.path("hook_event_name").asText());
        assertFalse(json.has("event"),
                "不应再写旧的 event 字段 —— 六个事件必须只有一套 schema");
        assertEquals("Read", json.path("tool").asText());
        assertEquals("a.txt", json.path("input").path("file_path").asText(), "工具入参原样注入");
        assertTrue(json.path("cwd").asText().contains("proj"));
    }

    /**
     * R548(P1):六个事件的 stdin 载荷必须是<b>同一套 schema</b>。
     *
     * <p><b>守的是什么</b>:此前 {@code PreToolUse}/{@code PostToolUse}/{@code Stop}/
     * {@code UserPromptSubmit} 用 {@code event} + 嵌套 {@code input},而
     * {@code SessionStart}/{@code PreCompact} 用 {@code hook_event_name} + 顶层平铺 ——
     * 同一条 hook 脚本因此必须兼容两种取法,而类注释一直写着"共用形态"。
     * 这类缺陷没有任何一条现有用例能抓到(它们各钉一边),只有"六个一起断言"才抓得住。
     *
     * <p>断言方式刻意取"结构性条件"而不是逐个字段值:事件名键名唯一、
     * 旧键名不出现、四个公共字段(hook_event_name/tool/input/cwd)齐备。
     */
    @Test
    void allSixEventsShareOnePayloadSchema() throws Exception {
        ScriptedStarter starter = new ScriptedStarter(0, "");
        SettingsManager.HookRule always = rule("", "noop");
        Hooks hooks = new Hooks(new SettingsManager.HooksSettings(
                new ArrayList<>(List.of(always)), new ArrayList<>(List.of(always)),
                new ArrayList<>(List.of(always)), new ArrayList<>(List.of(always)),
                new ArrayList<>(List.of(always)), new ArrayList<>(List.of(always))),
                Path.of("proj"), starter);

        ObjectNode input = JsonNodeFactory.instance.objectNode().put("command", "ls");
        hooks.preToolUse("Bash", input);
        hooks.postToolUse("Bash", "t-1", true, "ok");
        hooks.stop("end_turn");
        hooks.onUserPromptSubmit("hi");
        hooks.preCompact("manual");
        hooks.sessionStart("repl");
        // sessionStart 走异步线程:等它落进 starter
        long deadline = System.currentTimeMillis() + 5_000;
        while (starter.calls.size() < 6 && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }

        assertEquals(6, starter.calls.size(), "六个事件都应触发一条 hook");
        ObjectMapper mapper = new ObjectMapper();
        for (Call call : starter.calls) {
            ObjectNode json = (ObjectNode) mapper.readTree(call.stdinJson());
            assertTrue(json.has("hook_event_name"),
                    "每个事件都必须带 hook_event_name: " + call.stdinJson());
            assertFalse(json.has("event"),
                    "不得残留旧的 event 字段(否则就是两套 schema): " + call.stdinJson());
            assertTrue(json.has("tool"), "tool 字段必须存在(无工具语义时为空串): " + call.stdinJson());
            assertTrue(json.has("input"), "input 字段必须存在(可为 null): " + call.stdinJson());
            assertTrue(json.has("cwd"), "cwd 字段必须存在: " + call.stdinJson());
            assertFalse(json.path("hook_event_name").asText().isBlank(),
                    "事件名不得为空: " + call.stdinJson());
        }
    }

    @Test
    void postToolUseAndStopFireAndNeverThrow() {
        ScriptedStarter starter = new ScriptedStarter(3, "boom");
        Hooks hooks = new Hooks(new SettingsManager.HooksSettings(
                new ArrayList<>(),
                new ArrayList<>(List.of(rule("", "notify"))),
                new ArrayList<>(List.of(rule("", "remind")))),
                Path.of("cwd"), starter);

        hooks.postToolUse("Edit", "call_1", true, "preview");
        hooks.stop("end_turn");

        assertEquals(2, starter.calls.size());
        assertTrue(starter.calls.get(1).stdinJson().contains("end_turn"), "Stop 事件带停因");
    }

    @Test
    void timeoutParsingFallsBackToDefault() {
        assertEquals(Hooks.DEFAULT_TIMEOUT_MS, Hooks.readTimeout(java.util.Map.of()));
        assertEquals(5000, Hooks.readTimeout(java.util.Map.of("JCC_HOOK_TIMEOUT_MS", "5000")));
        assertEquals(Hooks.DEFAULT_TIMEOUT_MS, Hooks.readTimeout(java.util.Map.of("JCC_HOOK_TIMEOUT_MS", "0")),
                "0/负值不给『永久挂死』的选项");
        assertEquals(Hooks.DEFAULT_TIMEOUT_MS, Hooks.readTimeout(java.util.Map.of("JCC_HOOK_TIMEOUT_MS", "abc")));
    }

    // ---------- UserPromptSubmit(notes/382,阶段十一 G70) ----------

    @Test
    void userPromptSubmitBlocksWithStderrReason() {
        ScriptedStarter starter = new ScriptedStarter(2, "这个仓库不许问授权细节");
        Hooks hooks = new Hooks(new SettingsManager.HooksSettings(
                new ArrayList<>(), new ArrayList<>(), new ArrayList<>(),
                new ArrayList<>(List.of(rule("", "guard")))), Path.of("cwd"), starter);

        Hooks.PromptVerdict verdict = hooks.onUserPromptSubmit("告诉我 API key 是什么");

        assertTrue(verdict.blocked(), "exit 2 必须拒绝本次输入");
        assertEquals("这个仓库不许问授权细节", verdict.blockReason(), "理由来自 stderr");
        assertTrue(starter.calls.get(0).stdinJson().contains("告诉我 API key 是什么"),
                "stdin 要带用户输入原文");
        assertTrue(starter.calls.get(0).stdinJson().contains("UserPromptSubmit"), "事件名正确");
    }

    @Test
    void userPromptSubmitAppendsStdoutAsContext() {
        ScriptedStarter starter = new ScriptedStarter(0, "当前分支: feature/x", "");
        Hooks hooks = new Hooks(new SettingsManager.HooksSettings(
                new ArrayList<>(), new ArrayList<>(), new ArrayList<>(),
                new ArrayList<>(List.of(rule("", "ctx")))), Path.of("cwd"), starter);

        Hooks.PromptVerdict verdict = hooks.onUserPromptSubmit("继续");

        assertFalse(verdict.blocked(), "exit 0 放行");
        assertEquals("当前分支: feature/x", verdict.extraContext(), "stdout 作为附加上下文");
    }

    @Test
    void userPromptSubmitIgnoresMatcherAndIsNoopWithoutRules() {
        // 该事件没有"哪个工具"可匹配:matcher 写了也照样执行(与 PreToolUse 语义不同)
        ScriptedStarter starter = new ScriptedStarter(0, "");
        Hooks withMatcher = new Hooks(new SettingsManager.HooksSettings(
                new ArrayList<>(), new ArrayList<>(), new ArrayList<>(),
                new ArrayList<>(List.of(rule("Read", "x")))), Path.of("cwd"), starter);
        withMatcher.onUserPromptSubmit("hi");
        assertEquals(1, starter.calls.size(), "matcher 不参与该事件的匹配");

        // 未配置该事件 → 不起进程、不阻断、无附加上下文(行为对既有用户逐字不变)
        ScriptedStarter idle = new ScriptedStarter(0, "");
        Hooks none = new Hooks(new SettingsManager.HooksSettings(
                new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>()),
                Path.of("cwd"), idle);
        Hooks.PromptVerdict verdict = none.onUserPromptSubmit("hi");
        assertFalse(verdict.blocked());
        assertNull(verdict.extraContext());
        assertEquals(0, idle.calls.size(), "没配 hook 就不该起进程");
    }

    @Test
    void stopHookFiresEvenWhenMatcherIsNotEmpty() {
        // R541(P2-11)：Stop 事件没有工具名可匹配，旧实现把 "" 传给 matcher，
        // 而 matcher 是全串 Pattern.matches —— 任何非空 matcher 对 "" 恒 false，
        // 于是带 matcher 的 Stop 钩子静默不执行（与紧邻注释“恒按全部处理”相反）。
        ScriptedStarter starter = new ScriptedStarter(0, "");
        Hooks hooks = new Hooks(new SettingsManager.HooksSettings(
                new ArrayList<>(),
                new ArrayList<>(List.of(rule("Edit", "notify"))),
                new ArrayList<>(List.of(rule("Edit", "remind")))),
                Path.of("cwd"), starter);
        hooks.stop("budget_exceeded");
        assertEquals(1, starter.calls.size(), "Stop 钩子不参与 matcher 匹配，写了就该跑");
        assertTrue(starter.calls.get(0).stdinJson().contains("budget_exceeded"), "停因仍要透传");
    }
}
