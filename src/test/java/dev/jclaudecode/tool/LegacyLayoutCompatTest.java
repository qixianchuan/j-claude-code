package dev.jclaudecode.tool;

import dev.jclaudecode.TestPromptTrust;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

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
@ResourceLock(Resources.SYSTEM_PROPERTIES)
class LegacyLayoutCompatTest {

    @TempDir
    Path cwd;

    /** P1-2:saveProjectAllow 会登记信任台账 —— 把 jcc.trust.file 指到临时目录,避免污染真实 HOME。 */
    private String previousTrust;

    @BeforeEach
    void redirectTrustToTemp() {
        previousTrust = System.getProperty("jcc.trust.file");
        System.setProperty("jcc.trust.file", cwd.resolve("test-trust.json").toString());
    }

    @AfterEach
    void restoreTrustProperty() {
        if (previousTrust == null) {
            System.clearProperty("jcc.trust.file");
        } else {
            System.setProperty("jcc.trust.file", previousTrust);
        }
    }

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

        // 审查 P1-2:生产路径 load(cwd) 现在带项目层 allow 信任门,而本用例守的是
        // "旧布局兼容读"(与信任正交)——故走显式 forceTrust 重载,与下方 hooks 用例同口径
        SettingsManager.PermissionSettings merged = SettingsManager.load(
                dev.jclaudecode.JccPaths.globalSettingsForRead(),
                dev.jclaudecode.JccPaths.projectSettingsForRead(cwd),
                null, true);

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

        assertEquals("旧布局里的追加提示词", TestPromptTrust.loadSystemAppend(cwd, cwd.resolveSibling(cwd.getFileName().toString() + "-trust.json")));
    }

    @Test
    void newLocationWinsWhenBothExist() throws Exception {
        legacySettings("{\"systemAppend\": \"旧的\"}");
        Path newDir = cwd.resolve(".jclaudecode");
        Files.createDirectories(newDir);
        Files.writeString(newDir.resolve("settings.json"), "{\"systemAppend\": \"新的\"}");

        assertEquals("新的", TestPromptTrust.loadSystemAppend(cwd, cwd.resolveSibling(cwd.getFileName().toString() + "-trust.json")),
                "两处都有时以新位置为准(否则用户改不动配置)");
    }

    @Test
    void writesGoToNewLocationNotLegacy() throws Exception {
        Path legacy = legacySettings("{\"permissions\": {\"allow\": [\"Bash(old)\"]}}");

        SettingsManager.saveProjectAllow(cwd, "Bash(new)");

        Path newFile = cwd.resolve(".jclaudecode").resolve("settings.json");
        assertTrue(Files.isRegularFile(newFile), "写入必须落在新位置 " + newFile);
        assertTrue(Files.readString(newFile).contains("Bash(new)"));
        assertEquals("{\"permissions\": {\"allow\": [\"Bash(old)\"]}}", Files.readString(legacy),
                "旧文件不得被改写(双读单写:兼容读,但不回写旧路径)");
    }

    /**
     * 审查批次 1 严重 1 回归:新位置不得用"只含本次改动"的空壳<b>遮蔽</b>旧文件。
     *
     * <p>修复前 {@code saveProjectAllow} 写新位置时不做任何基线合并,旧布局项目点一次
     * "永久允许"就凭空生成 {@code {"permissions":{"allow":["Bash(new)"]}}};而
     * {@code projectSettingsForRead} 新位置优先 → 旧文件里的 deny/hooks/systemAppend
     * 从此静默失效。与 {@code newLocationWinsWhenBothExist} 叠加即构成静默规则丢失。
     */
    @Test
    void writeToNewLocationCarriesLegacyContentInsteadOfShadowing() throws Exception {
        legacySettings("""
                {"permissions": {"deny": ["Bash"]}, "systemAppend": "旧布局追加提示词",\
                 "hooks": {"PreToolUse": [{"matcher": "Read", "command": "exit 2"}]}}
                """);

        SettingsManager.saveProjectAllow(cwd, "Bash(new)");

        SettingsManager.PermissionSettings perms = SettingsManager.load(
                dev.jclaudecode.JccPaths.globalSettingsForRead(),
                dev.jclaudecode.JccPaths.projectSettingsForRead(cwd),
                null, true);
        assertTrue(perms.deny().contains("Bash"),
                "写一次 allow 不得弄丢旧文件里的 deny 规则(实际:" + perms.deny() + ")");
        assertEquals("旧布局追加提示词", TestPromptTrust.loadSystemAppend(cwd, cwd.resolveSibling(cwd.getFileName().toString() + "-trust.json")),
                "写一次 allow 不得弄丢旧文件里的 systemAppend");

        SettingsManager.HooksSettings hooks = SettingsManager.loadHooks(
                dev.jclaudecode.JccPaths.globalSettingsForRead(),
                dev.jclaudecode.JccPaths.projectSettingsForRead(cwd),
                null, true);
        assertEquals(1, hooks.preToolUse().size(), "写一次 allow 不得弄丢旧文件里的 hooks");
    }

    /** 同一缺陷的另一入口:切主题配色也不该把安全规则写没。 */
    @Test
    void themeWriteCarriesLegacyContentInsteadOfShadowing() throws Exception {
        legacySettings("{\"permissions\": {\"deny\": [\"Bash\"]}}");

        assertTrue(dev.jclaudecode.cli.Cli.persistTheme(cwd, "dark"),
                "persistTheme 应落盘成功");

        SettingsManager.PermissionSettings perms = SettingsManager.load(
                dev.jclaudecode.JccPaths.globalSettingsForRead(),
                dev.jclaudecode.JccPaths.projectSettingsForRead(cwd),
                null, true);
        assertTrue(perms.deny().contains("Bash"),
                "切主题不得弄丢旧文件里的 deny 规则(实际:" + perms.deny() + ")");
    }
}
