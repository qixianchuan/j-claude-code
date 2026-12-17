package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 38 批：BashTool 契约、输出预算与流捕获边界补测。
 *
 * <p>此前覆盖率 76.4%、分支 61.8%：退出码描述表、StreamCapture 截断/跨块多字节/读错误、
 * 超大 timeout 截断提示、stdout+stderr 双超预算的 keepHead 装配分支均无判别断言。
 */
class BashToolContractTest {

    @TempDir
    Path dir;

    private static ObjectNode command(String command) {
        return JsonNodeFactory.instance.objectNode().put("command", command);
    }

    @Test
    void blankCommandRejectedAndSpecContract() {
        BashTool tool = new BashTool();
        ToolContext ctx = new ToolContext(dir);
        ToolException ex = assertThrows(ToolException.class, () -> tool.invoke(ctx, command("   ")));
        assertEquals("command 不能为空。", ex.getMessage());

        ToolSpec spec = tool.spec();
        assertEquals("Bash", spec.name());
        assertEquals("command", spec.parameters().path("required").get(0).asText());
        assertEquals("integer", spec.parameters().path("properties").path("timeout").path("type").asText());
        assertEquals("boolean", spec.parameters().path("properties").path("background").path("type").asText());
        assertFalse(spec.readOnly(), "Bash 可能写盘，不能标记只读");
        assertTrue(spec.description().contains("background:true"), spec.description());
    }

    @Test
    void exitDescriptionCoversKnownAndUnknownCodes() {
        assertEquals("", BashTool.exitDescription(0));
        assertEquals("(命令内部错误)", BashTool.exitDescription(1));
        assertEquals("(误用-shell 命令)", BashTool.exitDescription(2));
        assertEquals("(命令不可执行——权限不足)", BashTool.exitDescription(126));
        assertEquals("(命令未找到——拼写错误或未安装)", BashTool.exitDescription(127));
        assertEquals("(被 Ctrl+C 中断——SIGINT)", BashTool.exitDescription(130));
        assertEquals("(被强制终止——SIGKILL/超时强杀)", BashTool.exitDescription(137));
        assertEquals("(SSH 连接失败或退出码超出范围)", BashTool.exitDescription(255));
        assertEquals("", BashTool.exitDescription(3), "未覆盖退出码不追加噪音描述");
        assertEquals("", BashTool.exitDescription(-1), "未知负退出码返回空串");
    }

    @Test
    void outputBudgetBoundaryAndMinimum() {
        long max = 1024 + 60 + 200;
        assertEquals(1024, BashTool.outputBudget(max, 60, 200), "恰等于下界应返回 1024");
        assertEquals(1024, BashTool.outputBudget(max - 1, 60, 200), "低于下界仍返回 1024");
        assertEquals(1025, BashTool.outputBudget(max + 1, 60, 200), "高于下界返回差值");
    }

    @Test
    void streamCaptureTruncatesAtLimitAndKeepsSplitMultibyte() {
        BashTool.StreamCapture exact = new BashTool.StreamCapture(
                new ByteArrayInputStream("a".repeat(30_000).getBytes(StandardCharsets.UTF_8)),
                StandardCharsets.UTF_8);
        exact.run();
        assertEquals(30_000, exact.capturedText().length());
        assertFalse(exact.truncated(), "恰 30000 字符不应标记截断");

        BashTool.StreamCapture over = new BashTool.StreamCapture(
                new ByteArrayInputStream("b".repeat(30_001).getBytes(StandardCharsets.UTF_8)),
                StandardCharsets.UTF_8);
        over.run();
        assertEquals(30_000, over.capturedText().length(), "超限后只保留 30000 字符");
        assertTrue(over.truncated(), "超过 30000 字符应标记截断");

        // 3 字节 UTF-8 字符跨 4096 字节读块边界：增量解码不得产生替换符
        byte[] cjk = "中".repeat(40_000).getBytes(StandardCharsets.UTF_8);
        BashTool.StreamCapture multi = new BashTool.StreamCapture(new ByteArrayInputStream(cjk),
                StandardCharsets.UTF_8);
        multi.run();
        assertEquals("中".repeat(30_000), multi.capturedText());
        assertFalse(multi.capturedText().contains("\uFFFD"), "跨块多字节不得被劈坏");
        assertTrue(multi.truncated());
    }

    @Test
    void streamCaptureIgnoresReadErrors() {
        InputStream failing = new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("closed");
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                throw new IOException("closed");
            }
        };
        BashTool.StreamCapture capture = new BashTool.StreamCapture(failing, StandardCharsets.UTF_8);
        capture.run();
        assertEquals("", capture.capturedText());
        assertFalse(capture.truncated());
    }

    @Test
    void oversizedTimeoutIsClampedAndPrompted() throws Exception {
        BashTool tool = new BashTool();
        ToolContext ctx = new ToolContext(dir);
        long max = BashTool.maxTimeoutMs();
        long requested = max + 1234;
        ObjectNode input = command("echo ok").put("timeout", requested);

        ToolResult result = tool.invoke(ctx, input);
        assertTrue(result.content().contains("[exit 0]"), result.content());
        assertTrue(result.content().contains("[提示] timeout 已从 " + requested + "ms 截断到 " + max + "ms(上限)"),
                result.content());

        // timeout=0 / 负数 / 非整数 → 回落默认上限，不报错也不触发截断提示
        ToolResult zero = tool.invoke(ctx, command("echo ok").put("timeout", 0));
        assertTrue(zero.content().contains("[exit 0]"), zero.content());
        assertFalse(zero.content().contains("[提示] timeout"), zero.content());
        ToolResult negative = tool.invoke(ctx, command("echo ok").put("timeout", -5));
        assertFalse(negative.content().contains("[提示] timeout"), negative.content());
        ToolResult nonInt = tool.invoke(ctx, command("echo ok").put("timeout", "abc"));
        assertTrue(nonInt.content().contains("[exit 0]"), nonInt.content());
    }

    @Test
    void largeStdoutAndStderrAreBudgetedWithFooterPreserved() throws Exception {
        String cmd = ShellRunner.isWindows()
                ? "$o = 1..12000 | ForEach-Object { 'out-line-' + $_ }; "
                + "$e = 1..12000 | ForEach-Object { 'err-line-' + $_ }; "
                + "$o; [Console]::Error.Write(($e -join [char]10))"
                : "for i in $(seq 1 12000); do echo out-line-$i; done; "
                + "for i in $(seq 1 12000); do echo err-line-$i >&2; done";
        ToolResult result = new BashTool().invoke(new ToolContext(dir), command(cmd));
        String content = result.content();

        assertTrue(content.contains("[stdout]"), content.substring(0, Math.min(200, content.length())));
        assertTrue(content.contains("[stderr]"), "stderr 块也应存在");
        assertTrue(content.contains("stdout 已按总预算截断,退出码与错误输出已保留"), content);
        assertTrue(content.contains("stderr 已按总预算截断"), content);
        assertTrue(content.contains("[exit 0]"), "footer 必须保留: " + content);
        assertTrue(content.length() <= TruncateService.DEFAULT_MAX_CHARS + 20,
                "最终长度应受总预算约束，实际 " + content.length());
    }
}