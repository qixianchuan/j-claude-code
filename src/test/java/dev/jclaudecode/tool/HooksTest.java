package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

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
        private final String stderr;

        ScriptedStarter(int exitCode, String stderr) {
            this.exitCode = exitCode;
            this.stderr = stderr;
        }

        @Override
        public Hooks.Result start(String command, String stdinJson) {
            calls.add(new Call(command, stdinJson));
            return new Hooks.Result(exitCode, "", stderr);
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

    @Test
    void stdinCarriesEventToolInputCwd() throws Exception {
        ScriptedStarter starter = new ScriptedStarter(0, "");
        Hooks hooks = new Hooks(new SettingsManager.HooksSettings(
                new ArrayList<>(List.of(rule("Read", "audit"))), new ArrayList<>(), new ArrayList<>()),
                Path.of("proj"), starter);
        ObjectNode input = JsonNodeFactory.instance.objectNode().put("file_path", "a.txt");

        hooks.preToolUse("Read", input);

        ObjectNode json = (ObjectNode) new ObjectMapper().readTree(starter.calls.get(0).stdinJson());
        assertEquals("PreToolUse", json.path("event").asText());
        assertEquals("Read", json.path("tool").asText());
        assertEquals("a.txt", json.path("input").path("file_path").asText(), "工具入参原样注入");
        assertTrue(json.path("cwd").asText().contains("proj"));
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
}
