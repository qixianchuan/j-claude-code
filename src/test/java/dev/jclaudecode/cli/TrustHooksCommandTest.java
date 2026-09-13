package dev.jclaudecode.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R488:/trust-hooks 命令——先展示 hooks 原文(informed consent)再写台账;
 * 二次调用幂等;无 hooks 段时明确说明无需授权。
 */
class TrustHooksCommandTest {

    @TempDir
    Path dir;

    private Path projectSettings(String hooksJson) throws Exception {
        Path f = dir.resolve(".jclaudecode").resolve("settings.json");
        Files.createDirectories(f.getParent());
        Files.writeString(f, hooksJson);
        return f;
    }

    @Test
    void showsContentThenTrustsThenIsIdempotent() throws Exception {
        projectSettings("{\"hooks\":{\"SessionStart\":[{\"command\":\"echo hi-from-project\"}]}}");
        Path trust = dir.resolve("trust.json");

        String first = Cli.handleTrustHooks(dir, trust);
        assertTrue(first.contains("已信任"), first);
        assertTrue(first.contains("下次启动生效"), "必须说明生效时机: " + first);
        assertTrue(first.contains("echo hi-from-project"),
                "必须展示将要授权的命令原文(不摘要替代): " + first);
        assertTrue(first.contains("重新授权"), "必须提示改动后需重新授权: " + first);
        assertTrue(Files.isRegularFile(trust), "台账应落盘");

        String second = Cli.handleTrustHooks(dir, trust);
        assertTrue(second.contains("已信任") && second.contains("无需重复授权"),
                "二次调用应幂等: " + second);
    }

    @Test
    void noHooksSectionNeedsNoTrust() throws Exception {
        projectSettings("{\"permissions\":{\"deny\":[]}}");

        String out = Cli.handleTrustHooks(dir, dir.resolve("trust.json"));

        assertTrue(out.contains("无需授权"), out);
    }

    @Test
    void missingSettingsFileIsHandled() {
        String out = Cli.handleTrustHooks(dir, dir.resolve("trust.json"));
        assertTrue(out.contains("无需授权"), "无项目设置文件时不应报错: " + out);
    }
}
