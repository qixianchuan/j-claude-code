package dev.jclaudecode.cli;

import dev.jclaudecode.JccPaths;
import dev.jclaudecode.TestPromptTrust;
import dev.jclaudecode.tool.SettingsManager;import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * /init 在旧布局项目下的遮蔽防护(审查批次 1 严重 1 回归)。
 *
 * <p>单独成文件而非并入 {@code InitCommandTest}:修复过程里发现该文件已含一批
 * UTF-8 受损的字符串字面量(历史编辑事故遗留),在同文件内做局部编辑容易把
 * 损坏的字节再次写回去 —— 本次已因此触发过一次编译失败并回滚。独立文件把
 * 新增断言与受损区域彻底隔开。
 *
 * <p>缺陷本身:旧布局项目(settings 只在 {@code .jcc/settings.json})执行 /init 时,
 * 旧实现会建出 {@code .jclaudecode/settings.json} 模板,而模板里带
 * {@code "deny": []}。由于 {@link JccPaths#projectSettingsForRead} 是新位置优先,
 * 新模板一旦存在就遮蔽旧文件,旧文件里的 deny / hooks / systemAppend 全部静默失效。
 * 用户为了"装好环境"跑官方推荐的初始化命令,反而丢掉安全规则 —— 这是最坏的触发路径。
 */
class InitCommandLegacyLayoutTest {

    @TempDir
    Path cwd;

    private ByteArrayOutputStream out;
    private PrintStream ps;

    @BeforeEach
    void setUp() {
        out = new ByteArrayOutputStream();
        ps = new PrintStream(out, true, StandardCharsets.UTF_8);
    }

    private String output() {
        return out.toString(StandardCharsets.UTF_8);
    }

    private Path seedLegacySettings(String json) throws Exception {
        Path legacyDir = cwd.resolve(".jcc");
        Files.createDirectories(legacyDir);
        Path file = legacyDir.resolve("settings.json");
        Files.writeString(file, json, StandardCharsets.UTF_8);
        return file;
    }

    @Test
    void doesNotCreateNewSettingsFileThatWouldShadowLegacy() throws Exception {
        seedLegacySettings("{\"permissions\": {\"deny\": [\"Bash\"]}}");

        Cli.handleInitCommand(cwd, ps);

        assertFalse(Files.exists(cwd.resolve(".jclaudecode/settings.json")),
                "旧布局下不得创建新 settings.json:空模板(deny=[])会遮蔽旧文件里的规则");
        assertTrue(output().contains("不创建"),
                "应向用户说明为何不创建,而不是静默跳过: " + output());
    }

    @Test
    void stillCreatesAssetSkeletonUnderJclaudecode() throws Exception {
        seedLegacySettings("{\"permissions\": {\"deny\": [\"Bash\"]}}");

        Cli.handleInitCommand(cwd, ps);

        for (String sub : new String[]{"skills", "commands", "agents"}) {
            assertTrue(Files.isDirectory(cwd.resolve(".jclaudecode").resolve(sub)),
                    "目录骨架仍应创建 —— 它与 settings.json 是两回事,不存在遮蔽问题");
        }
    }

    @Test
    void legacyDenyStillAppliesAfterInit() throws Exception {
        seedLegacySettings("{\"permissions\": {\"deny\": [\"Bash\"]}}");

        Cli.handleInitCommand(cwd, ps);

        SettingsManager.PermissionSettings perms = SettingsManager.load(cwd);
        assertTrue(perms.deny().contains("Bash"),
                "跑完 /init 后旧文件里的 deny 规则必须仍然生效(实际:" + perms.deny() + ")");
    }

    @Test
    void legacySystemAppendSurvivesInitAndReadPathStillPointsAtLegacy() throws Exception {
        Path legacy = seedLegacySettings("""
                {"systemAppend": "\\u65e7\\u5e03\\u5c40\\u8ffd\\u52a0",\
                 "hooks": {"PreToolUse": [{"matcher": "Read", "command": "exit 2"}]}}
                """);

        Cli.handleInitCommand(cwd, ps);

        assertTrue("旧布局追加".equals(TestPromptTrust.loadSystemAppend(cwd, cwd.resolveSibling(cwd.getFileName().toString() + "-trust.json"))),
                "跑完 /init 后 systemAppend 必须仍然生效");
        // 遮蔽的直接判据:读取路径仍应落在旧文件上。
        // 不断言 hooks 生效 —— 项目层 hooks 受信任门限制(ProjectTrust),未信任时
        // 本就不加载,那是正确的安全行为(仓库不能分发自动执行的 hook),
        // 与本缺陷无关。要断言 hooks 生效需显式信任,见 LegacyLayoutCompatTest。
        assertTrue(JccPaths.projectSettingsForRead(cwd).equals(legacy),
                "读取路径必须仍指向旧文件(实际:" + JccPaths.projectSettingsForRead(cwd)
                        + ",期望:" + legacy + ")");
    }

    @Test
    void freshProjectStillGetsTemplateWithDenyKey() throws Exception {
        // 非旧布局:模板照常创建,deny 键存在(这是 InitCommandTest 已覆盖的正向路径,
        // 此处只守住"新增的旧布局分支没有误伤新项目")
        Cli.handleInitCommand(cwd, ps);

        assertTrue(Files.exists(cwd.resolve(".jclaudecode/settings.json")),
                "全新项目仍应创建 settings.json 模板");
    }
}
