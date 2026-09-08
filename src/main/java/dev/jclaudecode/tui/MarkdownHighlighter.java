package dev.jclaudecode.tui;

/**
 * Markdown 代码块高亮(notes/45 D1~D4):给模型回复中的 ``` 围栏代码块与行内 `code`
 * 加上主题色 ANSI 序列,其余文本原样透传。
 *
 * <p>纯函数:不依赖 TUI 状态,输入文本 + 色板 → 输出带色文本,便于单测。
 * 设计取舍:
 * <ul>
 *   <li><b>围栏</b>:行首(允许前导空白){@code ```} 开/关代码块,块内用 {@link Palette#dim()}
 *       弱化色渲染;语言标签(如 {@code ```java})整行吞掉不显示;围栏行带尾随内容
 *       (如 {@code ```js const x=1})时只吞标记与标签,尾随内容按普通文本渲染;
 *       <b>未闭合围栏</b>(输出截断在代码块中间)对围栏后内容回退普通渲染,
 *       不把剩余正文全部误染成代码色。</li>
 *   <li><b>行内 code</b>:反引号包裹片段用 {@link Palette#toolColor()} 渲染;
 *       未闭合的反引号按原样保留(不猜补)。</li>
 *   <li><b>plain 无色降级</b>:色板工具色为空(如 {@link Palette#plain()}、NO_COLOR 场景)
 *       → 原样返回,一个 ANSI 都不插。</li>
 * </ul>
 */
public final class MarkdownHighlighter {

    private MarkdownHighlighter() {
    }

    /**
     * 给 Markdown 文本加代码高亮 ANSI。
     *
     * @param text    模型回复原文;null → 空串
     * @param palette 主题色板
     * @return 带 ANSI 的高亮文本;色板无工具色时原样返回(plain 降级,notes/45 D4)
     */
    public static String highlight(String text, Palette palette) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        // plain 降级:工具色为空 → 不着色(notes/45 D4)
        if (palette.toolColor().isEmpty()) {
            return text;
        }
        StringBuilder sb = new StringBuilder(text.length() + 64);
        boolean inFence = false;
        // 未闭合围栏的回滚点:打开围栏那一行之前 sb 的长度与行号
        int openSbLen = -1;
        int openLine = -1;
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (isFenceMarker(line)) {
                if (!inFence) {
                    openSbLen = sb.length();
                    openLine = i;
                }
                inFence = !inFence;
                String trailing = fenceTrailingContent(line);
                if (!trailing.isEmpty()) {
                    sb.append(highlightInline(trailing, palette));
                }
                if (i < lines.length - 1) {
                    sb.append('\n'); // 围栏行本身不渲染,保留换行
                }
                continue;
            }
            if (inFence) {
                sb.append(palette.dim()).append(line).append(Tui.RESET);
            } else {
                sb.append(highlightInline(line, palette));
            }
            if (i < lines.length - 1) {
                sb.append('\n');
            }
        }
        if (inFence) {
            // 模型输出截断在代码块中间:inFence 恒为 true 会把其后所有正文染成代码色,
            // 用户也看不出哪里被截断。回滚到围栏打开前,把围栏行(含尾随内容)与其后内容
            // 按普通文本重渲染,保证不误染大段正文。
            sb.setLength(openSbLen);
            for (int i = openLine; i < lines.length; i++) {
                String line = lines[i];
                if (isFenceMarker(line)) {
                    String trailing = fenceTrailingContent(line);
                    if (!trailing.isEmpty()) {
                        sb.append(highlightInline(trailing, palette));
                    }
                } else {
                    sb.append(highlightInline(line, palette));
                }
                if (i < lines.length - 1) {
                    sb.append('\n');
                }
            }
        }
        return sb.toString();
    }

    /** 行首(允许前导空白)是 ``` 的围栏标记;``` + 语言标签也算。 */
    private static boolean isFenceMarker(String line) {
        String stripped = line.stripLeading();
        return stripped.startsWith("```");
    }

    /**
     * 围栏行 ``` 之后的尾随内容:语言标签(如 {@code java})吞掉不显示;
     * 标签后还有内容(如 {@code ```js const x=1})时返回该内容,按普通文本渲染。
     */
    private static String fenceTrailingContent(String line) {
        String stripped = line.stripLeading().substring(3).stripLeading();
        if (stripped.isEmpty()) {
            return "";
        }
        int ws = 0;
        while (ws < stripped.length() && !Character.isWhitespace(stripped.charAt(ws))) {
            ws++;
        }
        return ws >= stripped.length() ? "" : stripped.substring(ws).stripLeading();
    }

    /** 行内 `code` 用工具色渲染;未闭合反引号原样保留。 */
    private static String highlightInline(String line, Palette palette) {
        StringBuilder sb = new StringBuilder(line.length() + 16);
        int idx = 0;
        while (idx < line.length()) {
            int open = line.indexOf('`', idx);
            if (open < 0) {
                sb.append(line, idx, line.length());
                break;
            }
            // 反引号前的内容原样
            sb.append(line, idx, open);
            int close = line.indexOf('`', open + 1);
            if (close < 0) {
                // 未闭合:反引号及之后原样保留(notes/45 D3)
                sb.append(line, open, line.length());
                break;
            }
            String code = line.substring(open + 1, close);
            sb.append(palette.toolColor()).append(code).append(Tui.RESET);
            idx = close + 1;
        }
        return sb.toString();
    }
}
