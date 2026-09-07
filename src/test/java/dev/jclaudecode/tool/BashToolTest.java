package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;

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
}
