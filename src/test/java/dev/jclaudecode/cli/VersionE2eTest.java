package dev.jclaudecode.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 第五波缺口闭环(notes/198,round 260):
 * G22 —— --version 端到端(run() 打印 "jcc <版本>" 返回 0);
 * G24 —— Cli.VERSION 与 pom.xml 版本同步守护(防手工漂移)。
 */
class VersionE2eTest {

    /** G22:run({"--version"}) 应打印 "jcc 0.4.0" 且退出码 0。 */
    @Test
    void runVersionPrintsAndExitsZero() {
        PrintStream originalOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
        try {
            int exit = Cli.run(new String[]{"--version"});
            assertEquals(0, exit, "--version 应返回退出码 0");
            assertEquals("jcc " + Cli.VERSION,
                    captured.toString(StandardCharsets.UTF_8).strip(),
                    "run 端到端应打印 'jcc <版本>'(notes/199 G22)");
        } finally {
            System.setOut(originalOut);
        }
    }

    /** G22b:-V 短旗标同路径。 */
    @Test
    void runVersionShortFlagSamePath() {
        PrintStream originalOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
        try {
            int exit = Cli.run(new String[]{"-V"});
            assertEquals(0, exit, "-V 应返回退出码 0");
            assertTrue(captured.toString(StandardCharsets.UTF_8).strip().startsWith("jcc "),
                    "-V 端到端应以 'jcc ' 开头: " + captured);
        } finally {
            System.setOut(originalOut);
        }
    }

    /** 非打包/IDE 环境回退到单一来源 VERSION（防过期硬编码），help 首行同源。 */
    @Test
    void runtimeVersionFallsBackToSingleSourceConstant() {
        String manifest = Cli.class.getPackage().getImplementationVersion();
        String expected = (manifest == null || manifest.isBlank()) ? Cli.VERSION : manifest;
        assertEquals(expected, Cli.version());
        if (manifest == null || manifest.isBlank()) {
            assertEquals(Cli.VERSION, Cli.version(), "非打包环境不得回退到过期版本常量");
        }
        ByteArrayOutputStream help = new ByteArrayOutputStream();
        Cli.help(new PrintStream(help, true, StandardCharsets.UTF_8));
        assertTrue(help.toString(StandardCharsets.UTF_8)
                        .startsWith("jClaudeCode " + Cli.version() + " ——"),
                "help 首行应使用运行时版本: " + help);
    }

    /** G24:Cli.VERSION 与 pom.xml <version> 一致(手工同步的守护测试,notes/198 G24)。 */
    @Test
    void cliVersionMatchesPom() throws Exception {
        // 测试工作目录 = 仓库根(maven surefire 默认 basedir)
        Path pom = Path.of("pom.xml").toAbsolutePath();
        assertTrue(Files.exists(pom), "应能从测试工作目录找到 pom.xml: " + pom);
        String content = Files.readString(pom, StandardCharsets.UTF_8);
        Matcher m = Pattern.compile("<version>([^<]+)</version>").matcher(content);
        assertTrue(m.find(), "pom.xml 应含 <version>");
        assertEquals(m.group(1), Cli.VERSION,
                "Cli.VERSION 应与 pom.xml 版本一致(手工同步守护,notes/198 G24)");
    }

    /** 当前态文档的版本口径必须与 Cli.VERSION 同步，防止发布后残留上一版本文案。 */
    @Test
    void currentStatusDocsMatchCliVersion() throws Exception {
        String version = Cli.VERSION;
        int lastDot = version.lastIndexOf('.');
        String minorTag = "v" + (lastDot > 0 ? version.substring(0, lastDot) : version);

        String readmeStatus = lineContaining("README.md", "**项目状态**");
        assertTrue(readmeStatus.contains(minorTag) && readmeStatus.contains(version),
                "README 状态行应同步版本 " + minorTag + " / " + version + ": " + readmeStatus);
        String readmeEnStatus = lineContaining("README.en.md", "**Status**");
        assertTrue(readmeEnStatus.contains(minorTag) && readmeEnStatus.contains(version),
                "README.en 状态行应同步版本 " + minorTag + " / " + version + ": " + readmeEnStatus);
        String usageVersion = lineContaining("USAGE.md", "> 版本:");
        assertTrue(usageVersion.contains(version), "USAGE 版本行应同步 " + version + ": " + usageVersion);
        String srsStatus = lineContaining("docs/srs.md", "> 状态:");
        assertTrue(srsStatus.contains(version), "SRS 状态行应同步 " + version + ": " + srsStatus);
        String openItemsVersion = lineContaining("docs/OPEN-ITEMS.md", "| 版本 |");
        assertTrue(openItemsVersion.contains(version), "OPEN-ITEMS 版本行应同步 " + version + ": " + openItemsVersion);
        String engineering = Files.readString(Path.of("docs/工程记录-迭代过程.md"), StandardCharsets.UTF_8);
        assertTrue(engineering.contains("版本 **" + version + "**"),
                "工程记录当前位置应同步版本 **" + version + "**");
    }

    private static String lineContaining(String relativePath, String marker) throws Exception {
        Path file = Path.of(relativePath).toAbsolutePath();
        assertTrue(Files.exists(file), "应存在文档: " + file);
        return Files.readAllLines(file, StandardCharsets.UTF_8).stream()
                .filter(line -> line.contains(marker))
                .findFirst()
                .orElseThrow(() -> new AssertionError("未找到含 " + marker + " 的行: " + relativePath));
    }
}
