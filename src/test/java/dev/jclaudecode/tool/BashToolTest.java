package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * BashTool 子进程收尾测试(审查 round 28 修复):
 * 关闭子进程 stdin 后读 stdin 的命令不会挂到超时;非零退出码如实回传。
 */
class BashToolTest {

    @TempDir
    Path dir;

    private static ObjectNode command(String command) {
        return JsonNodeFactory.instance.objectNode().put("command", command);
    }

    /**
     * 不显式传 timeout(默认 120s):若 stdin 未关闭,命令会一直阻塞,
     * assertTimeoutPreemptively 会在 15s 时判定失败。
     * Windows 走 PowerShell,cat 需要参数,用 [Console]::In.ReadToEnd() 读标准输入。
     */
    @Test
    void commandReadingStdinDoesNotHang() {
        BashTool tool = new BashTool();
        ToolContext ctx = new ToolContext(dir, new FileStateCache());
        String readStdin = ShellRunner.isWindows() ? "[Console]::In.ReadToEnd()" : "cat";

        ToolResult result = assertTimeoutPreemptively(Duration.ofSeconds(15),
                () -> tool.invoke(ctx, command(readStdin)));
        assertTrue(result.content().contains("[exit "), "应在超时前正常结束并回传退出码");
    }

    /** 非零退出码必须暴露给模型,否则模型会误以为命令成功。 */
    @Test
    void nonZeroExitCodeIsSurfaced() throws Exception {
        BashTool tool = new BashTool();
        ToolContext ctx = new ToolContext(dir, new FileStateCache());

        ToolResult result = tool.invoke(ctx, command("exit 3"));
        assertTrue(result.content().contains("[exit "), "输出应带退出码");
        assertFalse(result.content().contains("[exit 0]"), "失败命令不应报 0");
        assertTrue(result.content().contains("[exit 3]"), "应如实回传非零退出码");
    }

    /** 长命令显示截断(notes/72+100,R100):超 50 字符截断并补 ASCII '...',不含 U+2026。 */
    @Test
    void longCommandDisplayTruncatedWithAsciiDots() throws Exception {
        BashTool tool = new BashTool();
        ToolContext ctx = new ToolContext(dir, new FileStateCache());
        String longCmd = "echo " + "a".repeat(80) + " && echo done";
        ToolResult result = tool.invoke(ctx, command(longCmd));
        assertTrue(result.content().startsWith("$ "), "输出应以 $ 开头");
        String firstLine = result.content().split("\n", 2)[0];
        assertTrue(firstLine.contains("..."), "长命令应含 ASCII 截断标记: " + firstLine);
        assertFalse(firstLine.contains("…"), "不应含 Unicode 省略号: " + firstLine);
        assertTrue(firstLine.length() <= 55, "首行应被截断到约 50+3 字符: " + firstLine.length());
    }

    /** 短命令不截断(notes/104 D2):完整回显命令。 */
    @Test
    void shortCommandDisplayNotTruncated() throws Exception {
        BashTool tool = new BashTool();
        ToolContext ctx = new ToolContext(dir, new FileStateCache());
        ToolResult result = tool.invoke(ctx, command("echo ok"));
        String firstLine = result.content().split("\n", 2)[0];
        assertEquals("$ echo ok", firstLine, "短命令应完整回显");
        assertFalse(firstLine.contains("..."), "短命令不应截断");
    }

    /** 恰好 50 字符不截断(notes/140 D1):条件为 `> 50`,恰好 50 完整回显。 */
    @Test
    void exactlyFiftyCharsNotTruncated() throws Exception {
        BashTool tool = new BashTool();
        ToolContext ctx = new ToolContext(dir, new FileStateCache());
        String cmd = "echo " + "x".repeat(46); // 5 + 46 = 51? 精确构造 50 字符
        String fifty = cmd.length() > 50 ? cmd.substring(0, 50) : cmd;
        // 用 length==50 的合法命令:"echo " + 45 个 x = 50
        String boundary = "echo " + "x".repeat(45);
        assertEquals(50, boundary.length(), "前置:命令应为恰好 50 字符");
        ToolResult result = tool.invoke(ctx, command(boundary));
        String firstLine = result.content().split("\n", 2)[0];
        assertEquals("$ " + boundary, firstLine, "恰好 50 字符不应截断");
        assertFalse(firstLine.contains("..."), "恰好 50 字符不应含截断标记");
    }

    /** 51 字符截断为 50+"..."(notes/140 D1):长度 51 触发截断。 */
    @Test
    void fiftyOneCharsTruncatedToFiftyPlusDots() throws Exception {
        BashTool tool = new BashTool();
        ToolContext ctx = new ToolContext(dir, new FileStateCache());
        String boundary = "echo " + "x".repeat(46); // 5 + 46 = 51
        assertEquals(51, boundary.length(), "前置:命令应为恰好 51 字符");
        ToolResult result = tool.invoke(ctx, command(boundary));
        String firstLine = result.content().split("\n", 2)[0];
        assertEquals("$ " + boundary.substring(0, 50) + "...", firstLine,
                "51 字符应截断为 50+...: " + firstLine);
    }
}
