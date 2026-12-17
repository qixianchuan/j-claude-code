package dev.jclaudecode.tui;

import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 35 批：Tui.enabled() 环境开关真子进程验证。
 *
 * <p>enabled() 直接读 System.getenv，Java 21 不允许测试内改写进程环境；
 * 以当前 java 启动探测子进程，分别注入 JCC_ANSI / NO_COLOR 观察 stdout，
 * 覆盖显式关闭、大小写、default 与环境存在即禁用语义。
 */
class TuiEnabledEnvTest {

    /** 子进程入口：只打印 Tui.enabled()。 */
    public static void main(String[] args) {
        System.out.print(Tui.enabled());
    }

    @Test
    void enabledRespectsJccAnsiAndNoColorEnvironment() throws Exception {
        assertEquals("true", probe(null, null), "默认应启用 ANSI");
        assertEquals("false", probe("0", null), "JCC_ANSI=0 显式关闭");
        assertEquals("false", probe("false", null), "JCC_ANSI=false 忽略大小写关闭");
        assertEquals("false", probe("FALSE", null), "JCC_ANSI=FALSE 忽略大小写关闭");
        assertEquals("true", probe("1", null), "JCC_ANSI 非关闭值不干预");
        assertEquals("false", probe(null, ""), "NO_COLOR 存在即禁用（哪怕为空）");
        assertEquals("false", probe("1", "1"), "NO_COLOR 约定优先于默认开启");
    }

    private static String probe(String jccAnsi, String noColor) throws Exception {
        String javaBin = System.getProperty("java.home") + File.separator + "bin" + File.separator
                + (System.getProperty("os.name").toLowerCase().contains("win") ? "java.exe" : "java");
        String classpath = System.getProperty("surefire.test.class.path");
        if (classpath == null || classpath.isBlank()) {
            classpath = System.getProperty("java.class.path");
        }
        List<String> cmd = new ArrayList<>();
        cmd.add(javaBin);
        cmd.add("-cp");
        cmd.add(classpath);
        cmd.add(TuiEnabledEnvTest.class.getName());
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        pb.environment().remove("JCC_ANSI");
        pb.environment().remove("NO_COLOR");
        if (jccAnsi != null) {
            pb.environment().put("JCC_ANSI", jccAnsi);
        }
        if (noColor != null) {
            pb.environment().put("NO_COLOR", noColor);
        }
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        boolean exited = p.waitFor(20, TimeUnit.SECONDS);
        if (!exited) {
            p.destroyForcibly();
        }
        assertTrue(exited, "探测子进程超时");
        assertEquals(0, p.exitValue(), "探测子进程异常输出: " + out);
        return out;
    }
}