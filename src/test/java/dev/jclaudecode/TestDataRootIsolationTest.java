package dev.jclaudecode;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 测试数据根隔离不变量(round 493)。
 *
 * <p><b>为什么要有一条测试专门守这件事</b>:测试用 {@code @TempDir} 当 cwd 时,
 * 每个临时路径都会哈希出一个项目目录写进<b>真实</b> {@code ~/.jcc/projects}。
 * 实测一台机器上因此累积了 <b>12861 个目录、其中 7227 个完全空</b>。
 * 这类污染不会让任何测试变红 —— 它只会安静地把用户的目录塞满,
 * 所以必须由一条"不变量断言"来守:真被踩回去时立刻红,而不是等几个月后去数目录。
 *
 * <p>隔离手段见 {@code pom.xml} 的 surefire 配置({@code jcc.home=${project.build.directory}/test-home}),
 * 配合 {@link JccPaths#home()} 对 {@code jcc.home} 系统属性的支持。
 *
 * <p>若在 IDE 里直接跑单测而没带上该属性,本测试会失败 —— 这是<b>故意</b>的:
 * 与其让它安静地往用户家目录写垃圾,不如立刻告诉你补上 {@code -Djcc.home=<某临时目录>}。
 */
class TestDataRootIsolationTest {

    @Test
    void dataRootAndAssetRootMustNotPointAtTheRealHome() {
        Path realHome = Path.of(System.getProperty("user.home")).toAbsolutePath().normalize();

        assertNotNull(System.getProperty("jcc.home"),
                "测试必须通过 -Djcc.home / surefire 配置隔离数据根,"
                        + "否则会往真实 ~/.jcc 与 ~/.jclaudecode 写垃圾(round 493 的污染根因)");

        assertNotEquals(realHome.resolve(".jcc"), JccPaths.globalDataDir().toAbsolutePath().normalize(),
                "会话转写根不能落到真实 ~/.jcc");
        assertNotEquals(realHome.resolve(".jclaudecode"), JccPaths.globalAssetDir().toAbsolutePath().normalize(),
                "配置/扩展根不能落到真实 ~/.jclaudecode");
        assertNotEquals(realHome.resolve(".jcc").resolve("projects"),
                JccPaths.sessionsRoot().toAbsolutePath().normalize(),
                "会话项目目录根不能落到真实 ~/.jcc/projects");
    }
}
