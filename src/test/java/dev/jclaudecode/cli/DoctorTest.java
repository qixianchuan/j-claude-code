package dev.jclaudecode.cli;

import dev.jclaudecode.JccPaths;
import dev.jclaudecode.TestPromptTrust;
import dev.jclaudecode.llm.ProviderInfo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 环境自检(notes/381,阶段十一 G68)。
 *
 * <p>重点守护两件事:一是<b>不泄露密钥</b>(只给前 4 位与长度),
 * 二是<b>诊断口径与实际行为同源</b>(代理走 ProxySettings 的同一条回退链、
 * 扩展清单走 Skills/AgentRoles 的真实加载器)——诊断如果自己另算一套,
 * 那它给出的结论就只是"看起来对"。
 */
@ResourceLock(Resources.SYSTEM_PROPERTIES)
class DoctorTest {

    @TempDir
    Path dir;

    @Test
    void maskKeyKeepsHeadAndLengthOnly() {
        assertEquals("sk-a…(共 8 字符)", Doctor.maskKey("sk-abcde"));
        assertEquals("ab…(共 2 字符)", Doctor.maskKey("ab"), "短 key 也不整串露出");
        assertNull(Doctor.maskKey(null));
        assertNull(Doctor.maskKey("   "));
    }

    @Test
    void requiredKeyNameFollowsProvider() {
        assertEquals("ANTHROPIC_API_KEY", Doctor.requiredKeyName("anthropic"));
        assertEquals("ANTHROPIC_API_KEY", Doctor.requiredKeyName("claude"));
        assertEquals("OPENAI_API_KEY", Doctor.requiredKeyName("openai-compatible"));
        assertNull(Doctor.requiredKeyName("ollama"), "未知 provider 不猜密钥名");
    }

    @Test
    void keyCheckDistinguishesMissingPresentAndUnknown() {
        Doctor.Item missing = Doctor.keyCheck("anthropic", null);
        assertEquals(Doctor.Status.FAIL, missing.status(), "缺密钥是硬失败(启动会被拒)");
        assertTrue(missing.detail().contains("ANTHROPIC_API_KEY"));

        Doctor.Item present = Doctor.keyCheck("anthropic", "sk-ant-1234567890");
        assertEquals(Doctor.Status.OK, present.status());
        assertTrue(present.detail().contains("sk-a"), "只露前 4 位");
        assertFalse(present.detail().contains("1234567890"), "中间与尾部不得出现");

        Doctor.Item unknown = Doctor.keyCheck("ollama", null);
        assertEquals(Doctor.Status.WARN, unknown.status(), "未知 provider 给提示而不是判死");
    }

    @Test
    void proxyCheckUsesResolvedChain() {
        assertEquals("未配置(直连)", Doctor.proxyCheck(Map.of()).detail());

        Doctor.Item item = Doctor.proxyCheck(Map.of("https_proxy", "http://proxy.corp:8080"));
        assertTrue(item.detail().contains("http://proxy.corp:8080"),
                "通用小写变量名要被识别(与 ProxySettings 同一条回退链): " + item.detail());

        Doctor.Item jccWins = Doctor.proxyCheck(Map.of(
                "JCC_HTTPS_PROXY", "http://jcc:1", "https_proxy", "http://generic:2"));
        assertTrue(jccWins.detail().contains("http://jcc:1"), "JCC_* 优先: " + jccWins.detail());
    }

    @Test
    void layoutCheckWarnsOnLegacyLayout() throws Exception {
        Doctor.Item clean = Doctor.layoutCheck(dir, Map.of(), false);
        assertEquals(Doctor.Status.OK, clean.status());
        assertTrue(clean.detail().contains("未设置"), "未设 JCC_HOME 要明说: " + clean.detail());

        Files.createDirectories(JccPaths.legacyProjectDir(dir));
        Files.writeString(JccPaths.legacyProjectSettingsFile(dir), "{}");

        Doctor.Item legacy = Doctor.layoutCheck(dir, Map.of("JCC_HOME", "/tmp/home"), true);
        assertEquals(Doctor.Status.WARN, legacy.status(), "仍在用旧布局应提示");
        assertTrue(legacy.detail().contains("旧布局"), legacy.detail());
        assertTrue(legacy.detail().contains("生效"), "JCC_HOME 生效状态要报出来");
    }

    @Test
    void settingsCheckReportsRuleCounts() throws Exception {
        Files.createDirectories(JccPaths.projectAssetDir(dir));
        Files.writeString(JccPaths.projectSettingsFile(dir),
                "{\"permissions\": {\"allow\": [\"Bash(x)\"], \"deny\": [\"Read(./.env)\"]}}");

        // R518:项目层 allow 现需过 ProjectTrust(PERMISSIONS)信任门 —— 先登记,使 Doctor 报告
        // 的规则数与"信任后实际生效"一致;trust 台账指到临时目录,避免污染真实 HOME。
        Path trustFile = dir.resolve("test-trust.json");
        String prevTrust = System.getProperty("jcc.trust.file");
        System.setProperty("jcc.trust.file", trustFile.toString());
        try {
            dev.jclaudecode.tool.ProjectTrust.trust(
                    dev.jclaudecode.tool.ProjectTrust.Kind.PERMISSIONS,
                    trustFile, JccPaths.projectSettingsFile(dir),
                    dev.jclaudecode.tool.ProjectTrust.fingerprintOf(
                            dev.jclaudecode.tool.ProjectTrust.Kind.PERMISSIONS,
                            JccPaths.projectSettingsFile(dir)));

            Doctor.Item item = Doctor.settingsCheck(dir);

            assertEquals(Doctor.Status.OK, item.status());
            assertTrue(item.detail().contains("allow=1 deny=1"), item.detail());
        } finally {
            if (prevTrust == null) {
                System.clearProperty("jcc.trust.file");
            } else {
                System.setProperty("jcc.trust.file", prevTrust);
            }
        }
    }

    @Test
    void hooksCheckHonorsInjectedTrustEnv() throws Exception {
        // 第 17 批 §2.26（11-01 复审 §5.5）：Doctor 不再直读 System.getenv("JCC_TRUST_PROJECT_HOOKS")，
        // 改由注入的 env 表驱动加载与信任裁决 —— 测试无需改进程环境即可断言信任开关。
        Path projectSettings = JccPaths.projectSettingsFile(dir);
        Files.createDirectories(projectSettings.getParent());
        Files.writeString(projectSettings,
                "{\"hooks\": {\"PreToolUse\": [{\"matcher\": \"Read\", \"command\": \"exit 2\"}]}}");
        Path fakeHome = dir.resolve("home");
        Files.createDirectories(fakeHome);
        String prevHome = System.getProperty("jcc.home");
        String prevTrust = System.getProperty("jcc.trust.file");
        System.setProperty("jcc.home", fakeHome.toString());
        System.setProperty("jcc.trust.file", dir.resolve("trust.json").toString());
        try {
            Doctor.Item untrusted = Doctor.hooksCheck(dir, Map.of());
            assertEquals(Doctor.Status.WARN, untrusted.status(), "未信任的项目层 hooks 应标注 WARN");
            assertTrue(untrusted.detail().contains("未信任已跳过"), untrusted.detail());

            Doctor.Item trusted = Doctor.hooksCheck(dir, Map.of("JCC_TRUST_PROJECT_HOOKS", "1"));
            assertEquals(Doctor.Status.OK, trusted.status(), "注入环境变量放行后应合并项目层 hooks");
            assertTrue(trusted.detail().contains("PreToolUse=1"), trusted.detail());
        } finally {
            if (prevHome == null) {
                System.clearProperty("jcc.home");
            } else {
                System.setProperty("jcc.home", prevHome);
            }
            if (prevTrust == null) {
                System.clearProperty("jcc.trust.file");
            } else {
                System.setProperty("jcc.trust.file", prevTrust);
            }
        }
    }

    @Test
    void extensionCheckCountsLoadedSkills() throws Exception {
        Doctor.Item empty = Doctor.extensionCheck(dir);
        assertEquals(Doctor.Status.WARN, empty.status(), "一个扩展都没有时给出提示");

        Path skill = JccPaths.projectAssetDir(dir).resolve("skills").resolve("demo");
        Files.createDirectories(skill);
        Files.writeString(skill.resolve("SKILL.md"), "---\nname: demo\ndescription: 示例\n---\n正文");

        Path trustFile = dir.resolve("test-trust.json");
        String previousTrust = TestPromptTrust.install(trustFile);
        TestPromptTrust.trust(dir, trustFile);
        Doctor.Item one = Doctor.extensionCheck(dir);
        TestPromptTrust.restore(previousTrust);
        assertEquals(Doctor.Status.OK, one.status());
        assertTrue(one.detail().contains("技能=1"), one.detail());
    }

    @Test
    void mcpCheckWithoutConfigIsOk() {
        Doctor.Item item = Doctor.mcpCheck(dir, 0);
        assertEquals(Doctor.Status.OK, item.status(), "没配 MCP 不是问题");
        assertTrue(item.detail().contains(".mcp.json"), item.detail());
    }

    @Test
    void connectivityReportsFailureInsteadOfThrowing() {
        // 连不上的端点必须变成一条 ❌ 结论,而不是把 /doctor 整个搞崩
        Doctor.Item item = Doctor.connectivity("http://127.0.0.1:1", "sk-x", false);
        assertEquals(Doctor.Status.FAIL, item.status());
        assertTrue(item.detail().contains("失败"), item.detail());
    }

    @Test
    void renderSummarizesCounts() {
        List<Doctor.Item> items = List.of(
                new Doctor.Item("A", Doctor.Status.OK, "fine"),
                new Doctor.Item("B", Doctor.Status.WARN, "meh"),
                new Doctor.Item("C", Doctor.Status.FAIL, "broken"));

        String text = Doctor.render(items);

        assertEquals(1, Doctor.count(items, Doctor.Status.FAIL));
        assertEquals(1, Doctor.count(items, Doctor.Status.WARN));
        assertTrue(text.contains("✅ A: fine"), text);
        assertTrue(text.contains("1 项异常 / 1 项需注意"), text);
    }

    @Test
    void providerCheckShowsSource() {
        Doctor.Item item = Doctor.providerCheck(
                new ProviderInfo("anthropic", "Anthropic", "claude-sonnet-4-6"), "内置默认");
        assertTrue(item.detail().contains("claude-sonnet-4-6"), item.detail());
        assertTrue(item.detail().contains("内置默认"), "来源要可见: " + item.detail());
    }
}
