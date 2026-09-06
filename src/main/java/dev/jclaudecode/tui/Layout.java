package dev.jclaudecode.tui;

import java.util.ArrayList;
import java.util.List;

/**
 * 全屏布局纯函数(ADR-008 §2):UiState → 屏幕行缓冲;与上一帧逐行 diff 输出变化行。
 * 布局:首行状态栏;末行输入行;中间消息区(可滚动,scroll 单位:行,待用整块滚动优化)。
 * 单测友好:不触碰终端。
 */
public final class Layout {

    public record Frame(List<String> rows, int changedStart) {
    }

    /** 行差分:cursor 定位输出序列(整行重写,超简单)。 */
    public static List<Diff> diff(Frame previous, Frame current) {
        List<Diff> diffs = new ArrayList<>();
        int rows = Math.min(previous == null ? 0 : previous.rows().size(), current.rows().size());
        if (previous == null) {
            for (int r = 0; r < current.rows().size(); r++) {
                diffs.add(new Diff(r, current.rows().get(r)));
            }
            return diffs;
        }
        for (int r = 0; r < rows; r++) {
            if (!previous.rows().get(r).equals(current.rows().get(r))) {
                diffs.add(new Diff(r, current.rows().get(r)));
            }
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
            panelRows = Math.min(panel.size(), 6);
            for (int i = 0; i < panelRows; i++) {
                rows.add(truncate(panel.get(i), width));
            }
        }

        // 消息区(中间 height-2-panelRows 行)
        int messageRows = height - 2 - panelRows;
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

    /** 按显示宽度截断(简单按字符数;中文按 2 宽估算,超宽截断)。 */
    static String truncate(String text, int width) {
        if (text == null || width <= 0) {
            return "";
        }
        int w = 0;
        StringBuilder sb = new StringBuilder(width);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            int cw = c > 0x2E7F ? 2 : 1; // CJK 宽字符近似
            if (w + cw > width) {
                break;
            }
            sb.append(c);
            w += cw;
        }
        if (w < width) {
            sb.append(" ".repeat(width - w));
        }
        return sb.toString();
    }
}