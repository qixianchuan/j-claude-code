package dev.jclaudecode.tool;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** SettingsManager 测试(notes/13):分层合并、破 JSON 容错、Bash 永久写入。 */
class SettingsManagerTest {

    @TempDir
    Path dir;

    @Test
    void loadMergesGlobalAndProjectLists() throws Exception {
        Path global = dir.resolve("global.json");
        Path project = dir.resolve("project.json");
        Files.writeString(global, "{\"permissions\":{\"allow\":[\"Bash(npm run lint)\"],\"deny\":[\"Read(./.env)\"]}}");
        Files.writeString(project, "{\"permissions\":{\"allow\":[\"Bash(npm run test *)\"],\"deny\":[\"Bash(rm -*)\"]}}");

        SettingsManager.PermissionSettings merged = SettingsManager.load(global, project);

        assertEquals(2, merged.allow().size(), "allow 列表应跨层合并");
        assertTrue(merged.allow().contains("Bash(npm run lint)"));
        assertTrue(merged.allow().contains("Bash(npm run test *)"));
        assertEquals(2, merged.deny().size(), "deny 列表应跨层合并");
    }

    @Test
    void loadSkipsBrokenLayerWithWarning() throws Exception {
        Path global = dir.resolve("global.json");
        Path project = dir.resolve("project.json");
        Files.writeString(global, "{broken json,");
        Files.writeString(project, "{\"permissions\":{\"allow\":[\"Bash(echo hi)\"]}}");

        SettingsManager.PermissionSettings merged = SettingsManager.load(global, project);

        assertEquals(1, merged.allow().size(), "坏层应被跳过,好层不受影响");
        assertEquals("Bash(echo hi)", merged.allow().get(0));
    }

    @Test
    void saveProjectAllowWritesReloadsAndDedups() throws Exception {
        Path cwd = dir.resolve("repo");
        Files.createDirectories(cwd);
        SettingsManager.saveProjectAllow(cwd, "Bash(npm run build)");
        SettingsManager.saveProjectAllow(cwd, "Bash(npm run build)"); // 去重
        SettingsManager.saveProjectAllow(cwd, "Bash(npm run test)");

        SettingsManager.PermissionSettings merged = SettingsManager.load(
                dir.resolve("no-global.json"), cwd.resolve(".jcc").resolve("settings.json"));

        assertEquals(2, merged.allow().size());
        assertTrue(merged.allow().contains("Bash(npm run build)"));
        assertTrue(merged.allow().contains("Bash(npm run test)"));
    }

    @Test
    void saveProjectAllowRebuildsBrokenFile() throws Exception {
        Path cwd = dir.resolve("repo");
        Files.createDirectories(cwd.resolve(".jcc"));
        Files.writeString(cwd.resolve(".jcc").resolve("settings.json"), "{bad");

        SettingsManager.saveProjectAllow(cwd, "Bash(echo x)");

        SettingsManager.PermissionSettings merged = SettingsManager.load(
                dir.resolve("no-global.json"), cwd.resolve(".jcc").resolve("settings.json"));
        assertEquals(1, merged.allow().size());
    }
}