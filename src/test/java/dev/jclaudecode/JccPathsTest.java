package dev.jclaudecode;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 路径与配置根统一(notes/379,阶段十一 G63/G65)。
 *
 * <p>本测试守护两类性质:
 * <ol>
 *   <li><b>口径</b>:配置与扩展在 {@code .jclaudecode/},程序数据在 {@code .jcc/};
 *       全局根尊重 {@code JCC_HOME}(经注入接缝验证,不改真实环境变量);</li>
 *   <li><b>兼容</b>:旧项目 {@code .jcc/settings.json} 仍可被读取,且不被搬动——
 *       这条是"改布局但不破坏存量"的硬约束。</li>
 * </ol>
 */
class JccPathsTest {

    @TempDir
    Path dir;

    @Test
    void dirNamesEncodeTheOneRule() {
        assertEquals(".jclaudecode", JccPaths.ASSET_DIR, "配置与扩展目录名");
        assertEquals(".jcc", JccPaths.DATA_DIR, "程序内部数据目录名");
    }

    @Test
    void projectDirsNormalizeAndSeparate() {
        Path cwd = dir.resolve("p").resolve("..").resolve("proj");
        assertEquals(cwd.toAbsolutePath().normalize().resolve(".jclaudecode"),
                JccPaths.projectAssetDir(cwd), "项目配置根应规范化(cwd 里的 .. 不残留)");
        assertEquals(cwd.toAbsolutePath().normalize().resolve(".jcc"),
                JccPaths.legacyProjectDir(cwd), "旧项目配置根");
        assertEquals(JccPaths.projectAssetDir(cwd).resolve("settings.json"),
                JccPaths.projectSettingsFile(cwd));
    }

    @Test
    void globalRootHonorsInjectedHome() {
        // JCC_HOME 的贯通:同一注入 home 下,扩展资产与设置都随之走(此前只有 Skills 尊重它)
        Path home = dir.resolve("fake-home");
        Path asset = JccPaths.globalAssetDir(home);
        assertEquals(home.toAbsolutePath().normalize().resolve(".jclaudecode"), asset);
        assertEquals(asset.resolve("settings.json"), JccPaths.globalSettingsFile(home));
    }

    @Test
    void globalSettingsLiveUnderAssetRootAndDataUnderDataRoot() {
        // 生产路径(用真实 home 计算,但只算路径不落盘)
        assertEquals(JccPaths.globalAssetDir(), JccPaths.globalSettingsFile().getParent(),
                "全局设置属于'配置',应在 .jclaudecode 下");
        assertEquals(JccPaths.globalDataDir(), JccPaths.globalHistoryFile().getParent(),
                "输入历史属于'程序数据',应在 .jcc 下");
        assertEquals(JccPaths.globalDataDir(), JccPaths.sessionsRoot().getParent(),
                "会话转写属于'程序数据',应在 .jcc 下");
    }

    @Test
    void projectSettingsReadPrefersNewLocation() throws Exception {
        Files.createDirectories(JccPaths.projectAssetDir(dir));
        Files.writeString(JccPaths.projectSettingsFile(dir), "{}");
        Files.createDirectories(JccPaths.legacyProjectDir(dir));
        Files.writeString(JccPaths.legacyProjectSettingsFile(dir), "{}");

        assertEquals(JccPaths.projectSettingsFile(dir), JccPaths.projectSettingsForRead(dir),
                "两处都有时以新位置为准");
        assertFalse(JccPaths.usesLegacyProjectLayout(dir), "新位置存在即不算旧布局");
    }

    @Test
    void projectSettingsReadFallsBackToLegacy() throws Exception {
        // 反向断言:没有这条回退,老项目升级后设置会"凭空消失"
        Files.createDirectories(JccPaths.legacyProjectDir(dir));
        Path legacy = JccPaths.legacyProjectSettingsFile(dir);
        Files.writeString(legacy, "{\"allow\":[]}");

        assertEquals(legacy, JccPaths.projectSettingsForRead(dir), "只有旧位置时应回退读旧文件");
        assertTrue(JccPaths.usesLegacyProjectLayout(dir), "应能识别出仍在用旧布局,供 /doctor 提示");
        assertTrue(Files.exists(legacy), "读取不得搬动/删除旧文件");
    }

    @Test
    void projectSettingsReadReturnsNewPathWhenNeitherExists() {
        assertEquals(JccPaths.projectSettingsFile(dir), JccPaths.projectSettingsForRead(dir),
                "两处都没有时返回新位置(调用方按需创建)");
        assertFalse(JccPaths.usesLegacyProjectLayout(dir));
    }
}
