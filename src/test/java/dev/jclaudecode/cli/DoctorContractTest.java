package dev.jclaudecode.cli;

import dev.jclaudecode.JccPaths;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.testing.TestHttpServer;
import dev.jclaudecode.tool.ProjectTrust;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 37 批：Doctor 自检契约与边界补测。
 *
 * <p>此前定向 PIT 58 变异仅 33 killed（57%）、无覆盖 14：配置层分隔符、MCP 未授权/部分连接边界、
 * 会话检查、连通性空/非空模型列表、hooks 计数与 null env、render 全正常文案、key 边界均缺断言。
 */
@ResourceLock(Resources.SYSTEM_PROPERTIES)
class DoctorContractTest {

    @TempDir
    Path dir;

    private static <T> T withProp(String key, String value, ThrowingSupplier<T> body) throws Exception {
        String previous = System.getProperty(key);
        System.setProperty(key, value);
        try {
            return body.get();
        } finally {
            if (previous == null) {
                System.clearProperty(key);
            } else {
                System.setProperty(key, previous);
            }
        }
    }

    @FunctionalInterface
    private interface ThrowingSupplier<T> {
        T get() throws Exception;
    }

    @Test
    void maskKeyBoundaryAndBlankKeyCheck() {
        assertEquals("abcd…(共 4 字符)", Doctor.maskKey("abcd"), "4 字符整段保留前缀");
        assertEquals("abcd…(共 5 字符)", Doctor.maskKey("abcde"), "5 字符只保留前 4 位");
        assertEquals("abc…(共 3 字符)", Doctor.maskKey("  abc  "), "先 strip 再计长度");

        Doctor.Item blank = Doctor.keyCheck("anthropic", "   ");
        assertEquals(Doctor.Status.FAIL, blank.status(), "空白 key 等同未设置");
        assertTrue(blank.detail().contains("ANTHROPIC_API_KEY 未设置"), blank.detail());
        assertNull(Doctor.requiredKeyName(null), "null provider 不猜密钥名");
    }

    @Test
    void renderAllOkAndSingleLevelSummaries() {
        String allOk = Doctor.render(List.of(
                new Doctor.Item("A", Doctor.Status.OK, "fine"),
                new Doctor.Item("B", Doctor.Status.OK, "good")));
        assertTrue(allOk.contains("→ 全部正常"), allOk);
        assertEquals(0, Doctor.count(List.of(new Doctor.Item("A", Doctor.Status.OK, "x")),
                Doctor.Status.FAIL));

        String onlyWarn = Doctor.render(List.of(new Doctor.Item("B", Doctor.Status.WARN, "meh")));
        assertTrue(onlyWarn.contains("0 项异常 / 1 项需注意"), onlyWarn);

        String onlyFail = Doctor.render(List.of(new Doctor.Item("C", Doctor.Status.FAIL, "bad")));
        assertTrue(onlyFail.contains("1 项异常 / 0 项需注意"), onlyFail);
    }

    @Test
    void settingsCheckSeparatesTwoLayersAndReportsAbsentGlobal() throws Exception {
        Path fakeHome = dir.resolve("home");
        Files.createDirectories(fakeHome);
        Files.createDirectories(JccPaths.projectAssetDir(dir));
        Files.writeString(JccPaths.projectSettingsFile(dir), "{\"permissions\":{\"allow\":[]}}");

        Doctor.Item item = withProp("jcc.home", fakeHome.toString(), () -> {
            Doctor.Item result = Doctor.settingsCheck(dir);
            assertTrue(result.detail().startsWith(JccPaths.globalSettingsForRead().toString()),
                    "首层路径前不应有分隔符: " + result.detail());
            return result;
        });
        assertEquals(Doctor.Status.OK, item.status());
        assertTrue(item.detail().contains("(不存在) · "), "两层路径之间应有分隔符: " + item.detail());
        assertTrue(item.detail().contains(JccPaths.projectSettingsFile(dir).toString()), item.detail());
        assertTrue(item.detail().contains("规则 allow="), item.detail());
    }

    @Test
    void hooksCheckPublicNullEnvEmptyAndTwoRuleCounts() throws Exception {
        Path fakeHome = dir.resolve("home");
        Files.createDirectories(fakeHome);
        String prevTrust = System.getProperty("jcc.trust.file");
        try {
            System.setProperty("jcc.trust.file", dir.resolve("trust.json").toString());
            withProp("jcc.home", fakeHome.toString(), () -> {
                Doctor.Item publicItem = Doctor.hooksCheck(dir);
                assertNotNull(publicItem, "公开重载应可用 System.getenv() 正常返回");
                assertEquals(Doctor.Status.OK, publicItem.status());
                assertTrue(publicItem.detail().contains("未配置"), publicItem.detail());

                Doctor.Item nullEnv = Doctor.hooksCheck(dir, null);
                assertEquals(Doctor.Status.OK, nullEnv.status(), "null env 按空表处理");
                assertTrue(nullEnv.detail().contains("未配置"), nullEnv.detail());
                return "";
            });

            Path projectSettings = JccPaths.projectSettingsFile(dir);
            Files.createDirectories(projectSettings.getParent());
            Files.writeString(projectSettings,
                    "{\"hooks\":{\"PostToolUse\":[{\"matcher\":\"Read\",\"command\":\"exit 0\"}],"
                            + "\"Stop\":[{\"command\":\"exit 0\"}]}}");
            Doctor.Item untrusted = withProp("jcc.home", fakeHome.toString(),
                    () -> Doctor.hooksCheck(dir, Map.of()));
            assertEquals(Doctor.Status.WARN, untrusted.status(), untrusted.detail());
            assertTrue(untrusted.detail().contains("未信任已跳过"), untrusted.detail());

            Doctor.Item trusted = withProp("jcc.home", fakeHome.toString(),
                    () -> Doctor.hooksCheck(dir, Map.of("JCC_TRUST_PROJECT_HOOKS", "1")));
            assertEquals(Doctor.Status.OK, trusted.status(), trusted.detail());
            assertTrue(trusted.detail().contains("PostToolUse=1"), trusted.detail());
            assertTrue(trusted.detail().contains("Stop=1"), trusted.detail());
            assertTrue(!trusted.detail().contains("未配置"), "规则计数总计应非零: " + trusted.detail());
        } finally {
            if (prevTrust == null) {
                System.clearProperty("jcc.trust.file");
            } else {
                System.setProperty("jcc.trust.file", prevTrust);
            }
        }
    }

    @Test
    void mcpCheckUntrustedTrustedAndConnectedBoundary() throws Exception {
        Path trustFile = dir.resolve("trust-mcp.json");
        Path config = dir.resolve(ProjectTrust.MCP_FILE_NAME);
        Files.writeString(config,
                "{\"mcpServers\":{\"fs\":{\"command\":\"echo\",\"args\":[]}}}");

        String prevTrust = System.getProperty("jcc.trust.file");
        System.setProperty("jcc.trust.file", trustFile.toString());
        try {
            Doctor.Item untrusted = Doctor.mcpCheck(dir, 0);
            assertEquals(Doctor.Status.WARN, untrusted.status(), untrusted.detail());
            assertTrue(untrusted.detail().contains("声明 1 个,全部未授权已跳过启动"), untrusted.detail());

            ProjectTrust.trust(ProjectTrust.Kind.MCP, trustFile, config,
                    ProjectTrust.fingerprintOf(ProjectTrust.Kind.MCP, config));

            Doctor.Item noneConnected = Doctor.mcpCheck(dir, 0);
            assertEquals(Doctor.Status.WARN, noneConnected.status(), "有授权但零连接应提示");
            assertTrue(noneConnected.detail().contains("已授权 1 个,已连接 0 个"), noneConnected.detail());

            Doctor.Item allConnected = Doctor.mcpCheck(dir, 1);
            assertEquals(Doctor.Status.OK, allConnected.status(), "全部已连接应为 OK");
            assertTrue(allConnected.detail().contains("声明 1 个,已授权 1 个,已连接 1 个"),
                    allConnected.detail());
        } finally {
            if (prevTrust == null) {
                System.clearProperty("jcc.trust.file");
            } else {
                System.setProperty("jcc.trust.file", prevTrust);
            }
        }
    }

    @Test
    void sessionsCheckReturnsProjectKeyAndReadableCount() {
        Doctor.Item item = Doctor.sessionsCheck(dir);
        assertNotNull(item);
        assertEquals(Doctor.Status.OK, item.status(), item.detail());
        assertTrue(item.detail().startsWith("项目键 " + Session.projectKey(dir)), item.detail());
        assertTrue(item.detail().contains("可恢复会话 "), item.detail());
    }

    @Test
    void connectivityEmptyAndNonEmptyModelLists() throws Exception {
        try (TestHttpServer empty = TestHttpServer.start();
             TestHttpServer two = TestHttpServer.start()) {
            empty.text("/v1/models", 200, "application/json", "{\"data\":[]}");
            two.text("/v1/models", 200, "application/json",
                    "{\"data\":[{\"id\":\"m1\"},{\"id\":\"m2\"}]}");
            String emptyBase = empty.url("").replaceAll("/+$", "");
            String twoBase = two.url("").replaceAll("/+$", "");

            Doctor.Item none = Doctor.connectivity(emptyBase, "sk-x", false);
            assertEquals(Doctor.Status.WARN, none.status(), none.detail());
            assertTrue(none.detail().contains("端点可达但未返回模型列表"), none.detail());

            Doctor.Item ok = Doctor.connectivity(twoBase, "sk-x", false);
            assertEquals(Doctor.Status.OK, ok.status(), ok.detail());
            assertTrue(ok.detail().contains("端点可达,返回 2 个模型"), ok.detail());

            Doctor.Item okAnthropic = Doctor.connectivity(twoBase, "sk-x", true);
            assertEquals(Doctor.Status.OK, okAnthropic.status(), okAnthropic.detail());
        }
    }
}