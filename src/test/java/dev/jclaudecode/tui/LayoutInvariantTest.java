package dev.jclaudecode.tui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 审查 §2.20 / §2.25(round 490):布局在极端输入下仍必须守住"恰好 height 行"这个不变量。
 *
 * <p>Fullscreen 依赖该不变量做绝对行号定位({@code ESC[<row>;1H})——
 * 多一行就会把整屏顶出去,少一行则留下残影。
 */
class LayoutInvariantTest {

    private static UiState state(String input) {
        UiState s = new UiState();
        s.model = "claude-sonnet-4-6";
        s.session = "abcd1234";
        s.input = input;
        s.cursor = input.length();
        return s;
    }

    @Test
    void multilinePasteNeverExceedsHeight() {
        // 括号粘贴一段比终端还高的代码:inputRows.size() > height 时旧实现会被压成
        // "beforeInput = 0、rows 清空、再 addAll(inputRows)" → 总行数 = 粘贴行数 > height
        String pasted = String.join("\n", java.util.Collections.nCopies(40, "line of code"));

        for (int height : new int[]{3, 5, 8, 12, 24}) {
            Layout.Frame frame = Layout.compose(height, 60, state(pasted), false);
            assertEquals(height, frame.rows().size(),
                    "height=" + height + " 时帧行数必须等于 height,实际 " + frame.rows().size());
        }
    }

    @Test
    void multilinePasteKeepsTheLinesNearCursor() {
        // 夹住时保留的是靠近光标的尾部若干行(用户正在敲的部分),而不是头部
        String pasted = "first\nsecond\nthird\nfourth";

        Layout.Frame frame = Layout.compose(4, 60, state(pasted), false);

        assertEquals(4, frame.rows().size());
        String rendered = String.join("\n", frame.rows());
        assertTrue(rendered.contains("fourth"), "应保留光标附近的最后几行: " + rendered);
    }

    @Test
    void bmpEmojiCountsAsTwoColumns() {
        // ⏳(U+23F3)是 TUI 的 busy 指示;按 1 列算会让该行多出 1 列 → 终端自动换行
        UiState s = state("x");
        s.busy = true;

        Layout.Frame frame = Layout.compose(6, 40, s, false);

        for (String row : frame.rows()) {
            assertEquals(40, Layout.displayWidth(row),
                    "每行可见宽度必须等于 width,实际行: [" + row + "]");
        }
    }

    @Test
    void ambiguousWidthSymbolsStayOneColumn() {
        // 反向断言:⚠(U+26A0)是 East Asian Ambiguous,多数终端按 1 列渲染。
        // 若把它判成 2 列,权限提示行会开始错位 —— 只是把问题换到另一处。
        UiState s = state("x");
        s.permissionText = "⚠ 允许执行 Bash? [y/n]";

        Layout.Frame frame = Layout.compose(6, 40, s, false);

        for (String row : frame.rows()) {
            assertEquals(40, Layout.displayWidth(row), "行: [" + row + "]");
        }
    }

    @Test
    void charWidthsAreCorrect() {
        // 直接钉死关键字符的列宽,不依赖 compose 的逐行 pad 逻辑。
        // compose 的 pad 与 charWidth 同源:若 isBmpEmojiPresentation 被阉割,
        // compose 仍会按"算错后的 1 列"把整行 pad 到 40 列自洽 —— 上面两个
        // 经过 compose 的测试会恒绿。这里只测字符本身的宽度契约,绕开 pad,
        // 才能真正确认 ⏳ 等 BMP emoji 默认按 2 列、⚠ 等歧义字符按 1 列。
        assertEquals(2, Layout.displayWidth("\u23F3"), "BMP 内默认 emoji 呈现 ⏳ → 2 列");
        assertEquals(2, Layout.displayWidth("\u2705"), "✅ 默认 emoji 呈现 → 2 列");
        assertEquals(2, Layout.displayWidth("\u231B"), "⌛ 默认 emoji 呈现 → 2 列");
        assertEquals(1, Layout.displayWidth("\u26A0"), "⚠ East Asian Ambiguous 维持 1 列");
        assertEquals(1, Layout.displayWidth("\u2713"), "✓ 歧义宽度维持 1 列");
        assertEquals(2, Layout.displayWidth("\u4E2D"), "CJK 宽字符 2 列");
        assertEquals(1, Layout.displayWidth("a"), "ASCII 1 列");
    }

    @Test
    void tabAndControlCharsKeepRowsExactlyWidthWide() {
        // R508(审查 §3.2):终端把 TAB 推进到下一个 8 列制表位。若按 1 列计,行会被补到
        // width 却实际更宽 → 终端自动换行 → 其余按绝对行号定位的行整体错位;CR 更会回到行首。
        String row = Layout.truncate("a\tb\rX", 20);

        assertEquals(20, Layout.displayWidth(row), "含 TAB/CR 的行宽度仍须恰为 width: [" + row + "]");
        assertFalse(row.contains("\t"), "TAB 必须展开成空格,不能原样输出: [" + row + "]");
        assertFalse(row.contains("\r"), "CR 必须被丢弃(否则回到行首破坏定位): [" + row + "]");
        // 'a' 占 1 列,TAB 补 7 个空格到第 8 列,再接 'b'
        assertTrue(row.startsWith("a" + " ".repeat(7) + "b"),
                "TAB 应按 8 列制表位展开: [" + row + "]");
    }

    @Test
    void displayWidthIgnoresControlChars() {
        assertEquals(0, Layout.displayWidth("\t"), "TAB 本身不占可见列(展开由 truncate 负责)");
        assertEquals(0, Layout.displayWidth("\r"), "CR 不占列");
        assertEquals(0, Layout.displayWidth("\u0007"), "BEL 不占列");
        assertEquals(2, Layout.displayWidth("a\tb"), "只数可见字符");
    }
}
