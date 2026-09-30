package dev.jclaudecode.tool;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R488:ProjectTrust 信任台账——指纹只覆盖 hooks 子树、改一个字节即换指纹、
 * 台账损坏视为全部未授权(永远倒向"重新确认"而不是"误放行")。
 */
@ResourceLock(Resources.SYSTEM_PROPERTIES)
class ProjectTrustTest {

    @TempDir
    Path dir;

    private Path write(String name, String content) throws Exception {
        Path f = dir.resolve(name);
        Files.writeString(f, content);
        return f;
    }

    @Test
    void fingerprintCoversOnlyHooksSubtree() throws Exception {
        Path a = write("a.json", "{\"hooks\":{\"Stop\":[{\"command\":\"echo hi\"}]},"
                + "\"permissions\":{\"deny\":[\"Read(./.env)\"]},\"systemAppend\":\"x\"}");
        Path b = write("b.json", "{\"hooks\":{\"Stop\":[{\"command\":\"echo hi\"}]},"
                + "\"permissions\":{\"deny\":[]},\"systemAppend\":\"完全不同的内容\"}");

        assertEquals(ProjectTrust.fingerprintOf(ProjectTrust.Kind.HOOKS, a), ProjectTrust.fingerprintOf(ProjectTrust.Kind.HOOKS, b),
                "改 permissions/systemAppend 不应让 hooks 授权失效");
    }

    @Test
    void fingerprintChangesWhenHooksChange() throws Exception {
        Path a = write("a.json", "{\"hooks\":{\"Stop\":[{\"command\":\"echo hi\"}]}}");
        Path b = write("b.json", "{\"hooks\":{\"Stop\":[{\"command\":\"echo hi!\"}]}}");

        assertFalse(ProjectTrust.fingerprintOf(ProjectTrust.Kind.HOOKS, a).equals(ProjectTrust.fingerprintOf(ProjectTrust.Kind.HOOKS, b)),
                "hooks 内容改一个字节,指纹必须变化(否则 git pull 可换掉授权内容)");
    }

    @Test
    void noHooksOrBrokenFileYieldsEmptyFingerprint() throws Exception {
        assertEquals("", ProjectTrust.fingerprintOf(ProjectTrust.Kind.HOOKS, write("none.json", "{\"permissions\":{}}")),
                "无 hooks 段 → 空指纹(=没有要授权的东西)");
        assertEquals("", ProjectTrust.fingerprintOf(ProjectTrust.Kind.HOOKS, write("bad.json", "{ 这不是 JSON")),
                "解析失败 → 空指纹(保守:不执行)");
        assertEquals("", ProjectTrust.fingerprintOf(ProjectTrust.Kind.HOOKS, dir.resolve("missing.json")),
                "文件不存在 → 空指纹");
        assertEquals("", ProjectTrust.fingerprintOf(ProjectTrust.Kind.HOOKS, null));
    }

    @Test
    void trustFileHonorsSystemPropertyOverride() {
        // 测试隔离与"台账搬迁"共用同一开关:只换位置,不绕过裁决
        String previous = System.getProperty("jcc.trust.file");
        try {
            System.setProperty("jcc.trust.file", dir.resolve("custom-trust.json").toString());
            assertEquals(dir.resolve("custom-trust.json"), ProjectTrust.trustFile());
            System.clearProperty("jcc.trust.file");
            assertEquals(dev.jclaudecode.JccPaths.globalTrustFile(), ProjectTrust.trustFile(),
                    "无属性时回到 JCC_HOME 下的默认台账");
        } finally {
            if (previous == null) {
                System.clearProperty("jcc.trust.file");
            } else {
                System.setProperty("jcc.trust.file", previous);
            }
        }
    }

    @Test
    void trustRoundtripAndCorruptLedgerFallsBackToUntrusted() throws Exception {
        Path project = write("project.json", "{\"hooks\":{\"Stop\":[{\"command\":\"echo hi\"}]}}");
        Path trust = dir.resolve("trust.json");
        String fp = ProjectTrust.fingerprintOf(ProjectTrust.Kind.HOOKS, project);

        assertFalse(ProjectTrust.isTrusted(ProjectTrust.Kind.HOOKS, trust, project, fp), "空台账 → 未授权");

        ProjectTrust.trust(ProjectTrust.Kind.HOOKS, trust, project, fp);
        assertTrue(ProjectTrust.isTrusted(ProjectTrust.Kind.HOOKS, trust, project, fp), "登记后 → 已授权");
        assertTrue(Files.isRegularFile(trust), "台账应落盘");

        // 台账损坏 → 视为全部未授权(最坏结果是重新确认一次)
        Files.writeString(trust, "{{{损坏");
        assertFalse(ProjectTrust.isTrusted(ProjectTrust.Kind.HOOKS, trust, project, fp), "损坏台账不得误放行");
    }

    @Test
    void emptyFingerprintIsAlwaysTrusted() {
        assertTrue(ProjectTrust.isTrusted(ProjectTrust.Kind.HOOKS, dir.resolve("none.json"), dir.resolve("p.json"), ""),
                "空指纹(没有 hooks)不需要授权");
        assertTrue(ProjectTrust.isTrusted(ProjectTrust.Kind.HOOKS, dir.resolve("none.json"), null, "   "));
    }

    @Test
    void trustFlagParsingOnlyAcceptsExplicitTruthyValues() {
        assertTrue(ProjectTrust.parseTrustFlag("1"));
        assertTrue(ProjectTrust.parseTrustFlag("TRUE"));
        assertTrue(ProjectTrust.parseTrustFlag(" yes "));
        assertTrue(ProjectTrust.parseTrustFlag("On"));
        assertFalse(ProjectTrust.parseTrustFlag(null), "未设置 → 不信任");
        assertFalse(ProjectTrust.parseTrustFlag(""), "空串 → 不信任");
        assertFalse(ProjectTrust.parseTrustFlag("0"));
        assertFalse(ProjectTrust.parseTrustFlag("treu"), "拼错 → 按不信任处理(安全方向)");
        assertFalse(ProjectTrust.parseTrustFlag("x1"));
    }
}
