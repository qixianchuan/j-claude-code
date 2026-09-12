package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R471:hooks 新事件 PreCompact(同步)与 SessionStart(异步 fire-and-forget)。
 * payload 形态:{"hook_event_name":...,"cwd":...,<extra>}。
 */
class HooksNewEventsTest {

    @TempDir
    Path dir;

    /** 记录型 starter:收到的 command/stdin 存下来,返回固定成功。 */
    static final class RecordingStarter implements Hooks.ProcessStarter {
        final List<String> commands = new ArrayList<>();
        final List<String> payloads = new ArrayList<>();

        @Override
        public Hooks.Result start(String command, String stdin) {
            commands.add(command);
            payloads.add(stdin);
            return new Hooks.Result(0, "", "");
        }
    }

    private SettingsManager.HookRule rule(String cmd) {
        return new SettingsManager.HookRule("", cmd);
    }

    @Test
    void preCompactFiresSynchronouslyWithPayload() {
        RecordingStarter starter = new RecordingStarter();
        Hooks hooks = new Hooks(new SettingsManager.HooksSettings(
                new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>(),
                new ArrayList<>(List.of(rule("echo compacting"))), new ArrayList<>()),
                dir, starter);

        hooks.preCompact("manual");

        assertEquals(1, starter.commands.size());
        assertEquals("echo compacting", starter.commands.get(0));
        String payload = starter.payloads.get(0);
        assertTrue(payload.contains("\"PreCompact\""), "事件名应在 payload: " + payload);
        assertTrue(payload.contains("\"reason\":\"manual\""), "原因应在 payload: " + payload);
        assertTrue(payload.contains(dir.toString().replace("\\", "\\\\")), "cwd 应在 payload");
    }

    @Test
    void sessionStartFiresAsynchronously() throws Exception {
        RecordingStarter starter = new RecordingStarter();
        AtomicReference<String> seen = new AtomicReference<>();
        Hooks hooks = new Hooks(new SettingsManager.HooksSettings(
                new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>(),
                new ArrayList<>(), new ArrayList<>(List.of(rule("echo started")))),
                dir, starter);

        hooks.sessionStart("test");

        // 异步:轮询等 starter 记录(最多 5s)
        for (int i = 0; i < 50 && starter.commands.isEmpty(); i++) {
            Thread.sleep(100);
        }
        assertEquals(1, starter.commands.size(), "SessionStart 钩子应被异步执行");
        assertEquals("echo started", starter.commands.get(0));
        seen.set(starter.payloads.get(0));
        assertTrue(seen.get().contains("\"SessionStart\""), seen.get());
        assertTrue(seen.get().contains("\"source\":\"test\""), seen.get());
    }

    @Test
    void noRulesMeansNoInvocation() {
        RecordingStarter starter = new RecordingStarter();
        Hooks hooks = new Hooks(SettingsManager.HooksSettings.empty(), dir, starter);
        hooks.preCompact("manual");
        hooks.sessionStart("test");
        assertEquals(0, starter.commands.size(), "无配置规则时零调用(既有承诺:未配置时零进程)");
    }
}
