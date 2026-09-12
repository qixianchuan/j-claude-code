package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R452(G79):Bash 超时后进程树级联终止的行为测试。
 * 此前只 destroy 直接子进程,孙进程(ping -n 300)残留——正因没有行为测试,缺陷没暴露。
 * Windows 用 PING.EXE 的命令行(含 "-n 300" 标记)在 Win32_Process 里搜残留;
 * 非 Windows 平台跳过(taskkill 分支不可用,descendants 逻辑由 JVM 保证)。
 */
class BashProcessTreeTest {

    /** 轮询查 Windows 进程表里还有没有命令行含 marker 的进程。 */
    private static boolean markerProcessAlive() throws Exception {
        ProcessBuilder pb = new ProcessBuilder("powershell", "-NoProfile", "-Command",
                "Get-CimInstance Win32_Process | Where-Object { $_.CommandLine -match 'jcc-r452-marker' "
                        + "-and $_.CommandLine -notmatch 'Get-CimInstance' }"
                        + " | Measure-Object | Select-Object -ExpandProperty Count");
        pb.redirectErrorStream(true);
        Process p = pb.start();
        try (BufferedReader r = new BufferedReader(
                new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line = r.readLine();
            p.waitFor(15, TimeUnit.SECONDS);
            return line != null && !line.strip().isEmpty() && Integer.parseInt(line.strip()) > 0;
        }
    }

    @Test
    void timeoutKillsGrandchildProcesses(@TempDir Path dir) throws Exception {
        Assumptions.assumeTrue(BashTool.IS_WINDOWS, "仅 Windows 验证 taskkill /T 行为");

        // Windows 上 BashTool 走 PowerShell 包装(ShellRunner),PS 5.1 没有 `&` 后台语法,
        // 用 Start-Process 造孙进程(命令行带唯一 marker 供事后检索),前台 Start-Sleep 占住超时
        BashTool tool = new BashTool();
        ObjectNode args = JsonNodeFactory.instance.objectNode()
                .put("command",
                        "Start-Process powershell -WindowStyle Hidden "
                                + "-ArgumentList '-NoProfile','-Command','Start-Sleep 300 # jcc-r452-marker';"
                                + " Start-Sleep -Seconds 120")
                .put("timeout", 2000);

        long t0 = System.currentTimeMillis();
        ToolResult result = tool.invoke(new ToolContext(dir), args);
        long elapsed = System.currentTimeMillis() - t0;

        assertTrue(result.content().contains("超时") || result.content().contains("-1"),
                "超时路径应如实标注: " + result.content().substring(0, Math.min(160, result.content().length())));
        assertTrue(elapsed < 20_000, "超时返回应迅速(含杀树),实际 " + elapsed + "ms");

        // 轮询断言:10s 内孙进程应被级联终止(给 taskkill 一点生效时间);
        // 查询进程自身命令行也含 marker,用 $PID 排除
        boolean stillAlive = true;
        for (int i = 0; i < 10; i++) {
            stillAlive = markerProcessAlive();
            if (!stillAlive) {
                break;
            }
            Thread.sleep(1000);
        }
        assertEquals(false, stillAlive, "超时后孙进程(powershell marker)应已被级联终止,不再残留");
    }

    @Test
    void normalCommandUnaffectedByTreeKill(@TempDir Path dir) throws Exception {
        // 对照:正常结束的命令不受杀树逻辑影响(反向断言——R452 只改超时路径)
        BashTool tool = new BashTool();
        ToolResult result = tool.invoke(new ToolContext(dir),
                JsonNodeFactory.instance.objectNode().put("command", "echo hello-r452"));
        assertTrue(result.content().contains("hello-r452"), "正常命令输出不受影响: " + result.content());
        assertTrue(result.content().contains("0"), "退出码应为 0");
    }
}
