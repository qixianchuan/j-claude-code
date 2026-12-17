package dev.jclaudecode.tui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 区块式 UI 纯函数测试(notes/16):ANSI 清洗/区块头/分隔线/状态行。 */
class TuiTest {

    @Test
    void stripAnsiRemovesEscapeSequences() {
        assertEquals("hello world", Tui.stripAnsi("\u001B[31mhello\u001B[0m world"));
        assertEquals("ab\nb", Tui.stripAnsi("a\u001B[1;34mb\u001B[0m\nb"), "转义序列清空后文本粘连,换行保留");
        assertEquals("plain", Tui.stripAnsi("plain"));
        assertEquals("", Tui.stripAnsi(null));
        // 复杂形如 38;5;123m
        assertEquals("x", Tui.stripAnsi("\u001B[38;5;123mx\u001B[0m"));
    }

    @Test
    void headersDifferByColorFlag() {
        assertTrue(Tui.userHeader(true).startsWith("\u001B[36m"));
        assertTrue(Tui.assistantHeader(true).startsWith("\u001B[35m"));
        assertFalse(Tui.userHeader(false).contains("\u001B["), "降级模式不应含 ANSI");
        assertEquals("┌─ 你", Tui.userHeader(false));
        assertEquals("┌─ jClaudeCode", Tui.assistantHeader(false));
    }

    @Test
    void sepAndFooter() {
        assertTrue(Tui.sep(true).startsWith("\u001B[2m"));
        assertEquals("└──────", Tui.sep(false));

        String footer = Tui.footer(false, "claude-sonnet-4-6", "[OK] ~1234 tokens", "abcd1234");
        assertTrue(footer.contains("claude-sonnet-4-6"));
        assertTrue(footer.contains("1234"));
        assertTrue(footer.contains("abcd1234"));
        assertTrue(footer.contains("/compact"), "状态行应含命令提示");
        // null 缺省容错
        assertTrue(Tui.footer(false, null, null, null).contains("模型: ?"));
    }

    @Test
    void footerOmitsBlankSegmentsAndSupportsColor() {
        assertEquals("模型: m | s | /exit 退出 /compact 压缩 /model 切模型",
                Tui.footer(false, "m", null, "s"), "tokenStatus 为空应整段省略");
        assertEquals("模型: m | t | /exit 退出 /compact 压缩 /model 切模型",
                Tui.footer(false, "m", "t", null), "sessionLabel 为空应整段省略");
        assertEquals("模型: ? | t | s | /exit 退出 /compact 压缩 /model 切模型",
                Tui.footer(false, "   ", "t", "s"), "空白模型退化为 ?");
        assertEquals("模型: ? | /exit 退出 /compact 压缩 /model 切模型",
                Tui.footer(false, " ", "  ", " "), "全部空白时不留空分隔符");

        String colored = Tui.footer(true, "m", "t", "s");
        assertTrue(colored.startsWith(Tui.DIM), colored);
        assertTrue(colored.endsWith(Tui.RESET), colored);
    }

    @Test
    void stripAnsiNullAndUnknownOscKept() {
        assertEquals("", Tui.stripAnsi(null));
        assertEquals("a\u001B]0;title\u0007b", Tui.stripAnsi("a\u001B]0;title\u0007b"),
                "stripAnsi 只清 CSI，不碰 OSC");
    }

    @Test
    void toolLineWrapsInColor() {
        assertTrue(Tui.toolLine(true, "⚙ Bash").startsWith("\u001B[32m"));
        assertEquals("⚙ Bash", Tui.toolLine(false, "⚙ Bash"));
    }
}