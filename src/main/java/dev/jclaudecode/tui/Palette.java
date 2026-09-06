package dev.jclaudecode.tui;

/**
 * 全屏 TUI 主题(SP2c):区块/工具/状态色板,渲染层注入(便于单测与 /theme 切换)。
 * default = 现有配色(淡青用户/品红助手);plain = 无前景色(纯黑底白字,极简)。
 */
public record Palette(String userColor, String assistantColor, String toolColor, String dim) {

    /** 默认主题:与 Tui 历史配色一致。 */
    public static Palette defaults() {
        return new Palette(Tui.CYAN, Tui.MAGENTA, Tui.GREEN, Tui.DIM);
    }

    /** 极简主题:去掉前景色,仅保留弱化(dim)层次。 */
    public static Palette plain() {
        return new Palette("", "", "", Tui.DIM);
    }

    /** 按环境变量 JCC_THEME 解析(default/plain;未知回落 default)。 */
    public static Palette fromEnv() {
        String theme = System.getenv("JCC_THEME");
        if (theme != null && "plain".equalsIgnoreCase(theme.strip())) {
            return plain();
        }
        return defaults();
    }
}