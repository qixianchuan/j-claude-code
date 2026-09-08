package dev.jclaudecode.tui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * MarkdownHighlighter 测试(notes/45 D6):
 * 围栏块识别、语言标签吞掉、行内 code、未闭合原样、plain 无色、普通文本无侵入。
 */
class MarkdownHighlighterTest {

    private static final Palette P = Palette.defaults(); // 非 plain,启用着色

    @Test
    void fenceBlockIsDimmed() {
        String text = "如下:\n```java\nint x = 1;\n```\n结束";
        String out = MarkdownHighlighter.highlight(text, P);
        // 代码行被 dim 包裹
        assertTrue(out.contains(Tui.DIM + "int x = 1;" + Tui.RESET), "代码行应有 dim 包裹: " + out);
        // 围栏行与语言标签不显示
        assertFalse(out.contains("```"), "围栏标记应被吞掉: " + out);
        // 普通文本原样
        assertTrue(out.contains("如下:") && out.contains("结束"), "围栏外文本应原样: " + out);
    }

    @Test
    void languageTagIsSwallowed() {
        String out = MarkdownHighlighter.highlight("```python\nprint(1)\n```", P);
        assertFalse(out.contains("python"), "语言标签不应显示: " + out);
        assertTrue(out.contains("print(1)"), "代码内容应保留: " + out);
    }

    @Test
    void inlineCodeUsesToolColor() {
        String out = MarkdownHighlighter.highlight("运行 `mvn test` 即可", P);
        assertTrue(out.contains(P.toolColor() + "mvn test" + Tui.RESET), "行内 code 应有工具色: " + out);
        assertTrue(out.contains("运行") && out.contains("即可"), "行内 code 外文本原样: " + out);
    }

    @Test
    void unclosedBacktickKeptAsIs() {
        String out = MarkdownHighlighter.highlight("这里有个 `未闭合", P);
        assertFalse(out.contains(Tui.RESET), "未闭合不应插入 ANSI: " + out);
        assertTrue(out.contains("`未闭合"), "未闭合反引号原样保留: " + out);
    }

    @Test
    void plainPaletteReturnsTextUnchanged() {
        String text = "```java\nint x;\n```\n`inline`";
        String out = MarkdownHighlighter.highlight(text, Palette.plain());
        assertFalse(out.contains("\u001B["), "plain 不应含任何 ANSI: " + out);
        assertTrue(out.equals(text), "plain 应原样返回");
    }

    @Test
    void plainTextUnaffected() {
        String text = "没有代码块的普通文本";
        String out = MarkdownHighlighter.highlight(text, P);
        assertTrue(out.equals(text), "无代码块时不应改动文本: " + out);
    }

    @Test
    void nullTextReturnsEmpty() {
        assertTrue(MarkdownHighlighter.highlight(null, P).isEmpty());
    }

    @Test
    void multipleInlineCodesOnOneLine() {
        String out = MarkdownHighlighter.highlight("用 `a` 和 `b` 比较", P);
        assertTrue(out.contains(P.toolColor() + "a" + Tui.RESET), "第一个行内 code: " + out);
        assertTrue(out.contains(P.toolColor() + "b" + Tui.RESET), "第二个行内 code: " + out);
    }

    // ---- 未闭合围栏与围栏行尾随内容 ----

    @Test
    void unclosedFenceFallsBackToPlainRendering() {
        // 模型输出截断在代码块中间:其后内容不得被整体染成代码色
        String text = "前文如下:\n```java\nint x = 1;\nint y = 2;";
        String out = MarkdownHighlighter.highlight(text, P);
        assertFalse(out.contains("```"), "围栏标记仍应吞掉: " + out);
        assertFalse(out.contains("java"), "语言标签仍应吞掉: " + out);
        assertFalse(out.contains(Tui.DIM + "int x = 1;"), "未闭合围栏后的内容不应按代码色渲染: " + out);
        assertTrue(out.contains("int x = 1;") && out.contains("int y = 2;"),
                "截断块的内容应按普通文本保留: " + out);
        assertTrue(out.contains("前文如下:"), "围栏前文本原样: " + out);
    }

    @Test
    void closedFenceStillDimmedAfterUnclosedFix() {
        // 防回归:未闭合回退不能影响正常闭合的围栏
        String out = MarkdownHighlighter.highlight("```java\nint x = 1;\n```\n正文", P);
        assertTrue(out.contains(Tui.DIM + "int x = 1;" + Tui.RESET), "闭合围栏仍按代码色渲染: " + out);
        assertTrue(out.contains("正文"), "围栏外文本原样: " + out);
    }

    @Test
    void fenceLineWithTrailingContentKeepsContent() {
        // ```js const x=1 :只吞标记与语言标签,尾随内容按普通文本渲染
        String text = "```js const x=1\nlet y = 2;\n```";
        String out = MarkdownHighlighter.highlight(text, P);
        assertFalse(out.contains("```"), "围栏标记吞掉: " + out);
        assertFalse(out.contains("js"), "语言标签吞掉: " + out);
        assertTrue(out.contains("const x=1"), "围栏行尾随内容应保留: " + out);
        assertFalse(out.contains(Tui.DIM + "const x=1"), "尾随内容不按代码色渲染: " + out);
        assertTrue(out.contains(Tui.DIM + "let y = 2;" + Tui.RESET), "后续代码行仍 dim: " + out);
    }

    @Test
    void unclosedFenceWithTrailingContentOnOpenLine() {
        // 未闭合 + 打开行带尾随内容:两者都要正常降级
        String text = "```js const x=1\nlet y = 2;";
        String out = MarkdownHighlighter.highlight(text, P);
        assertFalse(out.contains("```") && out.contains("js"), "标记与标签吞掉: " + out);
        assertTrue(out.contains("const x=1") && out.contains("let y = 2;"),
                "内容按普通文本保留: " + out);
        assertFalse(out.contains(Tui.DIM), "未闭合时不插任何代码色: " + out);
    }
}
