package dev.jclaudecode.tool;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 旧项目布局兼容读(notes/379,阶段十一 G65)。
 *
 * <p>取舍原则 2 是"改磁盘布局必须双读单写、旧布局可读"。这里用真实文件验证:
 * 只存在于旧 {@code <cwd>/.jcc/settings.json} 的配置,升级后仍要生效——
 * 否则老用户会看到"我的权限规则/钩子/追加提示词全都失效了"。
 */
class LegacyLayoutCompatTest {

    @TempDir
    Path cwd;

    private Path legacySettings(String json) throws Exception {
        Path legacyDir = cwd.resolve(".jcc");
        Files.createDirectories(legacyDir);
        Path file = legacyDir.resolve("settings.json");
        Files.writeString(file, json);
        return file;
    }

    @Test
    void permissionsStillLoadFromLegacyDir() throws Exception {
        legacySettings("""
                {"permissions": {"allow": ["Bash(npm test*)"], "deny": ["Read(./.env)"]}}
                """);

        SettingsManager.PermissionSettings merged = SettingsManager.load(cwd);

        assertTrue(merged.allow().contains("Bash(npm test*)"),
                "旧位置里的 allow 规则必须仍然生效: " + merged.allow());
        assertTrue(merged.deny().contains("Read(./.env)"),
                "旧位置里的 deny 规则必须仍然生效: " + merged.deny());
    }

    @Test
    void hooksStillLoadFromLegacyDir() throws Exception {
        legacySettings("""
                {"hooks": {"PreToolUse": [{"matcher": "Read", "command": "exit 2"}]}}
                """);

        // R488:生产路径 loadHooks(cwd) 现在带项目层信任门,而本用例守的是"旧布局兼容读"
        // (与信任正交)——故走显式 forceTrust 重载,把信任裁决排除在断言之外
        SettingsManager.HooksSettings hooks = SettingsManager.loadHooks(
                dev.jclaudecode.JccPaths.globalSettingsForRead(),
                dev.jclaudecode.JccPaths.projectSettingsForRead(cwd),
                null, true);

        assertEquals(1, hooks.preToolUse().size(), "旧位置里的 hooks 必须仍然生效");
        assertEquals("Read", hooks.preToolUse().get(0).matcher());
    }

    @Test
    void systemAppendStillLoadsFromLegacyDir() throws Exception {
        legacySettings("{\"systemAppend\": \"旧布局里的追加提示词\"}");

        assertEquals("旧布局里的追加提示词", SettingsManager.loadSystemAppend(cwd).systemAppend());
    }

    @Test
    void newLocationWinsWhenBothExist() throws Exception {
        legacySettings("{\"systemAppend\": \"旧的\"}");
        Path newDir = cwd.resolve(".jclaudecode");
        Files.createDirectories(newDir);
        Files.writeString(newDir.resolve("settings.json"), "{\"systemAppend\": \"新的\"}");

        assertEquals("新的", SettingsManager.loadSystemAppend(cwd).systemAppend(),
                "两处都有时以新位置为准(否则用户改不动配置)");
    }

    @Test
    void writesGoToNewLocationNotLegacy() throws Exception {
        Path legacy = legacySettings("{\"permissions\": {\"allow\": [\"Bash(old)\"]}}");

        SettingsManager.saveProjectAllow(cwd, "Bash(new)");

        Path newFile = cwd.resolve(".jclaudecode").resolve("settings.json");
        assertTrue(Files.isRegularFile(newFile), "写入必须落在新位置: " + newFile);
        assertTrue(Files.readString(newFile).contains("Bash(new)"));
        assertEquals("{\"permissions\": {\"allow\": [\"Bash(old)\"]}}", Files.readString(legacy),
                "旧文件不得被改写(双读单写:兼容读,但不回写旧路径)");
    }
}
