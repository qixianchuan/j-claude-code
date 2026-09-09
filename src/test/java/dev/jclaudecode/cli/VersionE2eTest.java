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
 * 第五波缺口闭环(notes/199,round 260):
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
}
