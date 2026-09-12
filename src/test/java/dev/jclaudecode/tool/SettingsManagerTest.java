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
                dir.resolve("no-global.json"), cwd.resolve(".jclaudecode").resolve("settings.json"));

        assertEquals(2, merged.allow().size());
        assertTrue(merged.allow().contains("Bash(npm run build)"));
        assertTrue(merged.allow().contains("Bash(npm run test)"));
    }

    @Test
    void saveProjectAllowRebuildsBrokenFile() throws Exception {
        Path cwd = dir.resolve("repo");
        Files.createDirectories(cwd.resolve(".jclaudecode"));
        Files.writeString(cwd.resolve(".jclaudecode").resolve("settings.json"), "{bad");

        SettingsManager.saveProjectAllow(cwd, "Bash(echo x)");

        SettingsManager.PermissionSettings merged = SettingsManager.load(
                dir.resolve("no-global.json"), cwd.resolve(".jclaudecode").resolve("settings.json"));
        assertEquals(1, merged.allow().size());
    }

    @Test
    void underscorePrefixedKeysAreIgnored() throws Exception {
        // G20 闭环(notes/187 D1):/init 模板的 _mcpAuth/_example 等下划线键不应影响规则解析
        Path global = dir.resolve("global.json");
        Path project = dir.resolve("project.json");
        Files.writeString(global, "{\"_mcpAuth\":\"见 .mcp.json\",\"_example\":{\"deny\":[\"不应被读到\"]},"
                + "\"permissions\":{\"deny\":[\"Read(./.env)\"]}}");
        Files.writeString(project, "{\"permissions\":{\"allow\":[\"Bash(echo hi)\"]},\"_mcpAuth\":\"x\"}");

        SettingsManager.PermissionSettings merged = SettingsManager.load(global, project);

        assertEquals(1, merged.allow().size(), "_example 里的 deny 不应混入 allow");
        assertTrue(merged.deny().contains("Read(./.env)"), "permissions.deny 应正常解析");
        assertTrue(merged.allow().contains("Bash(echo hi)"), "project allow 应正常解析");
    }

    @Test
    void loadSystemAppendReadsTemplateCamelCaseKey() throws Exception {
        // G20 闭环(notes/187 D1):/init 模板写的是 systemAppend(camelCase),readAppend 应能读到
        Path cwd = dir.resolve("repo");
        Files.createDirectories(cwd);
        // 与 /init 模板同构:systemAppend + _mcpAuth + _example
        Path settings = SettingsManager.projectSettingsFile(cwd);
        Files.createDirectories(settings.getParent());
        Files.writeString(settings,
                "{\"deny\":[],\"allow\":[],\"systemAppend\":\"你可以用中文回复,除非用户指定英文。\","
                        + "\"_mcpAuth\":\"MCP OAuth 见 .mcp.json\",\"_example\":{}}");

        SettingsManager.PromptSettings ps = SettingsManager.loadSystemAppend(cwd);
        assertEquals("你可以用中文回复,除非用户指定英文。",
                ps.systemAppend(), "模板 camelCase systemAppend 应被读取(notes/187 D1)");
    }

    @Test
    void loadHooksMergesBothLayers() throws Exception {
        Path global = dir.resolve("global.json");
        Path project = dir.resolve("project.json");
        Files.writeString(global,
                "{\"hooks\":{\"PreToolUse\":[{\"matcher\":\"Bash\",\"command\":\"global-guard\"}],"
                        + "\"Stop\":[{\"command\":\"global-stop\"}]}}");
        Files.writeString(project,
                "{\"hooks\":{\"PreToolUse\":[{\"matcher\":\"Read\",\"command\":\"project-guard\"}]}}");

        SettingsManager.HooksSettings hooks = SettingsManager.loadHooks(global, project);

        assertEquals(2, hooks.preToolUse().size(), "两层规则累加,先全局后项目");
        assertEquals("global-guard", hooks.preToolUse().get(0).command());
        assertEquals("project-guard", hooks.preToolUse().get(1).command());
        assertEquals(1, hooks.stop().size());
        assertEquals(0, hooks.postToolUse().size());
    }

    @Test
    void loadHooksSkipsBrokenLayerAndCommandlessRules() throws Exception {
        Path global = dir.resolve("broken.json");
        Files.writeString(global, "{\"hooks\": NOT-JSON");
        Path project = dir.resolve("project.json");
        Files.writeString(project,
                "{\"hooks\":{\"PreToolUse\":["
                        + "{\"matcher\":\"Read\"},"                     // 缺 command → 跳过
                        + "{\"matcher\":\"Write\",\"command\":\"ok\"}]}}");

        SettingsManager.HooksSettings hooks = SettingsManager.loadHooks(global, project);

        assertEquals(1, hooks.preToolUse().size(), "坏层只跳过该层;缺 command 的规则被过滤");
        assertEquals("ok", hooks.preToolUse().get(0).command());
    }

    @Test
    void loadHooksWithNoFilesIsEmptyNotNull() {
        SettingsManager.HooksSettings hooks = SettingsManager.loadHooks(
                dir.resolve("missing-global.json"), dir.resolve("missing-project.json"));
        assertEquals(0, hooks.preToolUse().size());
        assertEquals(0, hooks.postToolUse().size());
        assertEquals(0, hooks.stop().size());
    }
}