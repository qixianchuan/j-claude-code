package dev.jclaudecode.tui;

import java.util.ArrayList;
import java.util.List;

/**
 * 全屏布局纯函数(ADR-008 §2):UiState → 屏幕行缓冲;与上一帧逐行 diff 输出变化行。
 * 布局:首行状态栏;末行输入行;中间消息区(可滚动,scroll 单位:行,待用整块滚动优化)。
 * 单测友好:不触碰终端。
 */
public final class Layout {

    /** 工具面板最多占用的行数(超出部分不渲染,避免挤爆消息区)。 */
    private static final int MAX_PANEL_ROWS = 6;

    public record Frame(List<String> rows, int changedStart) {
    }

    /** 行差分:cursor 定位输出序列(整行重写,超简单)。 */
    public static List<Diff> diff(Frame previous, Frame current) {
        List<Diff> diffs = new ArrayList<>();
        if (previous == null) {
            for (int r = 0; r < current.rows().size(); r++) {
                diffs.add(new Diff(r, current.rows().get(r)));
            }
            return diffs;
        }
        int shared = Math.min(previous.rows().size(), current.rows().size());
        for (int r = 0; r < shared; r++) {
            if (!previous.rows().get(r).equals(current.rows().get(r))) {
                diffs.add(new Diff(r, current.rows().get(r)));
            }
        }
        // 终端变高(如 resize 后)时,新增的行此前从未输出过,必须补发,
        // 否则这些行在屏幕上永远是空白(审查 round 28 修复)。
        for (int r = shared; r < current.rows().size(); r++) {
            diffs.add(new Diff(r, current.rows().get(r)));
        }
        return diffs;
    }

    public record Diff(int row, String content) {
    }

    private Layout() {
    }

    /**
     * 渲染一帧。
     *
     * @param height 终端行数
     * @param width  终端列数
     * @param state  状态快照
     * @param ansi   是否输出 SGR 颜色
     */
    public static Frame compose(int height, int width, UiState state, boolean ansi) {
        return compose(height, width, state, ansi, Palette.defaults());
    }

    /** 带主题渲染(SP2c):区块色/工具面板/弱化文本按 palette 取色。 */
    public static Frame compose(int height, int width, UiState state, boolean ansi, Palette palette) {
        List<String> rows = new ArrayList<>(height);
        // 状态栏(首行)
        String header = "jcc | " + model(state.model) + (state.tokenStatus.isBlank() ? "" : " | " + state.tokenStatus)
                + " | " + state.session + (state.busy ? " | ⏳ 运行中" : "");
        rows.add(truncate(emit(ansi, palette.dim(), header), width));

        // 工具面板(SP2b:Tab 折叠;折叠或空时不占行)
        int panelRows = 0;
        if (state.panelOpen && !state.toolEvents.isEmpty()) {
            List<String> panel = new ArrayList<>();
            panel.add(emit(ansi, palette.toolColor(), "⚙ 工具面板(Tab 折叠↑) 最近 " + state.toolEvents.size() + " 条"));
            for (String event : state.toolEvents) {
                panel.add("  " + event);
            }
            // 面板行数必须同时受 MAX_PANEL_ROWS 与 height 约束:只受前者约束时,
            // 小终端(height=5)+ 面板展开会产出超过 height 的行,渲染后光标定位越界、
            // 画面错乱(审查 round 28 修复)。
            panelRows = Math.min(Math.min(panel.size(), MAX_PANEL_ROWS), Math.max(0, height - 2));
            for (int i = 0; i < panelRows; i++) {
                rows.add(truncate(panel.get(i), width));
            }
        }

        // 消息区(中间 height-2-panelRows 行);height 过小时钳到 0,不能为负
        int messageRows = Math.max(0, height - 2 - panelRows);
        List<String> messageLines = new ArrayList<>();
        for (UiState.Block block : state.blocks) {
            String color = "你".equals(block.title()) ? palette.userColor() : palette.assistantColor();
            messageLines.add(emit(ansi, color, "┌─ " + block.title()));
            for (String line : block.lines()) {
                messageLines.add(line.isEmpty() ? " " : line);
            }
            messageLines.add(emit(ansi, palette.dim(), "└──────"));
        }
        if (messageLines.isEmpty()) {
            messageLines.add("  欢迎!输入任务开始(如: 看看这个仓库结构 / 修改 README 标题并验证)");
        }
        int total = messageLines.size();
        int scrollMax = Math.max(0, total - messageRows);
        int offset = Math.max(0, Math.min(state.scroll == Integer.MAX_VALUE ? scrollMax : state.scroll, scrollMax));
        for (int r = 0; r < messageRows; r++) {
            int index = offset + r;
            rows.add(index < total ? truncate(messageLines.get(index), width) : truncate("", width));
        }

        // 不变量:末行固定为输入行,故此处必须恰好 height-1 行。
        // 面板展开或 height 极小时上面可能超产或不足,统一对齐。
        int beforeInput = Math.max(0, height - 1);
        if (rows.size() > beforeInput) {
            rows.subList(beforeInput, rows.size()).clear();
        }
        while (rows.size() < beforeInput) {
            rows.add(truncate("", width));
        }

        // 权限/斜杠提示行(SP2b/SP2c):覆盖输入行上一行(倒数第二行),保持总行数=height;权限优先
        String hint = state.permissionText;
        if (hint.isEmpty() && !state.busy && state.input.startsWith("/") && !state.input.equals("/")) {
            hint = "斜杠命令: /exit 退出   /compact 压缩   /model [名] 切模型   /theme [default|plain]";
        }
        if (!hint.isEmpty() && rows.size() >= 2) {
            rows.set(rows.size() - 2, truncate(emit(ansi, palette.toolColor(), hint), width));
        }

        // 输入行(末行)
        StringBuilder inputRow = new StringBuilder(Tui.stripAnsi(state.notice.isEmpty()
                ? (state.busy ? "(运行中,ENTER 稍候)" : "你> ") : state.notice));
        if (state.notice.isEmpty()) {
            inputRow.append(state.input);
            if (state.cursor >= 0 && state.cursor <= state.input.length()) {
                inputRow.insert(inputRow.length() - (state.input.length() - state.cursor), "▌");
            }
        }
        rows.add(truncate(inputRow.toString(), width));
        return new Frame(rows, 0);
    }

    /** 主题化输出:色码空或 ansi=false 时不加 SGR。 */
    private static String emit(boolean ansi, String color, String text) {
        if (!ansi || color == null || color.isEmpty()) {
            return text;
        }
        return color + text + Tui.RESET;
    }

    private static String model(String model) {
        return model.isBlank() ? "?" : model;
    }

    /**
     * 按显示宽度截断(不足补空格)。
     *
     * <p>ANSI 转义序列不计入可见宽度;若原文含 SGR 且被截断,补 {@link Tui#RESET} 闭合,
     * 否则颜色会泄漏到后续所有行。增补平面字符(emoji)按 2 列计,组合附加符号按 0 列计。
     */
    static String truncate(String text, int width) {
        if (text == null || width <= 0) {
            return "";
        }
        int w = 0;
        boolean colored = false;
        StringBuilder sb = new StringBuilder(width + 16);
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == ESC) {
                int end = ansiSequenceEnd(text, i);
                colored = true;
                sb.append(text, i, end);
                i = end;
                continue;
            }
            int cp = text.codePointAt(i);
            int cw = charWidth(cp);
            if (w + cw > width) {
                break;
            }
            sb.appendCodePoint(cp);
            w += cw;
            i += Character.charCount(cp);
        }
        if (colored) {
            sb.append(Tui.RESET);
        }
        if (w < width) {
            sb.append(" ".repeat(width - w));
        }
        return sb.toString();
    }

    private static final char ESC = 0x1B;

    /** 返回从 start 起的 ANSI 转义序列结束下标(不含)。 */
    private static int ansiSequenceEnd(String text, int start) {
        int i = start + 1;
        if (i >= text.length()) {
            return text.length();
        }
        char kind = text.charAt(i);
        if (kind == '[') {
            // CSI:参数/中间字节后以 0x40-0x7E 的终止字节结束
            i++;
            while (i < text.length()) {
                char c = text.charAt(i);
                if (c >= 0x40 && c <= 0x7E) {
                    return i + 1;
                }
                i++;
            }
            return text.length();
        }
        if (kind == ']') {
            // OSC:以 BEL(0x07)或 ST(ESC \)结束
            i++;
            while (i < text.length()) {
                char c = text.charAt(i);
                if (c == 0x07) {
                    return i + 1;
                }
                if (c == ESC && i + 1 < text.length() && text.charAt(i + 1) == '\\') {
                    return i + 2;
                }
                i++;
            }
            return text.length();
        }
        return Math.min(i + 1, text.length());
    }

    /** 单个码点的显示列宽:组合符号 0 列,CJK/增补平面 2 列,其余 1 列。 */
    private static int charWidth(int codePoint) {
        if (codePoint == 0) {
            return 0;
        }
        int type = Character.getType(codePoint);
        if (type == Character.NON_SPACING_MARK || type == Character.ENCLOSING_MARK
                || (codePoint >= 0xFE00 && codePoint <= 0xFE0F)) {
            return 0; // 组合附加符号 / 变体选择符不占列
        }
        if (codePoint > 0xFFFF) {
            return 2; // emoji 等增补平面字符
        }
        return codePoint > 0x2E7F ? 2 : 1; // CJK 宽字符近似
    }
}