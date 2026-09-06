package dev.jclaudecode.tui;

import java.util.regex.Pattern;

/**
 * 区块式 UI(v0.3 SP1,notes/16):零依赖 ANSI 渲染纯函数。
 * - 每条消息一个区块:彩色标题行 + 内容 + 分隔线;工具行缩进块内;
 * - 状态行:模型 · token 用量 · 会话 · 斜杠命令提示;
 * - 模型输出先 stripAnsi 再回显(防转义序列破坏渲染,notes/16 D5);
 * - JCC_ANSI=0 / NO_COLOR → 纯文本降级(notes/16 D4)。
 */
public final class Tui {

    public static final String RESET = "\u001B[0m";
    public static final String BOLD = "\u001B[1m";
    public static final String DIM = "\u001B[2m";
    public static final String CYAN = "\u001B[36m";
    public static final String GREEN = "\u001B[32m";
    public static final String YELLOW = "\u001B[33m";
    public static final String MAGENTA = "\u001B[35m";

    private static final Pattern ANSI = Pattern.compile("\u001B\\[[0-9;?]*[a-zA-Z]");

    private Tui() {
    }

    /** 剔除 ANSI 转义序列(模型输出/工具预览使用,notes/16 D5)。 */
    public static String stripAnsi(String text) {
        return text == null ? "" : ANSI.matcher(text).replaceAll("");
    }

    /** 用户消息区块标题行。 */
    public static String userHeader(boolean color) {
        return color ? CYAN + "┌─ 你" + RESET : "┌─ 你";
    }

    /** 助手消息区块标题行。 */
    public static String assistantHeader(boolean color) {
        return color ? MAGENTA + "┌─ jClaudeCode" + RESET : "┌─ jClaudeCode";
    }

    /** 区块尾分隔线。 */
    public static String sep(boolean color) {
        return color ? DIM + "└──────" + RESET : "└──────";
    }

    /** 状态行:模型 · token 用量 · 会话 · 命令提示(notes/16 D3)。 */
    public static String footer(boolean color, String model, String tokenStatus, String sessionLabel) {
        String text = "模型: " + (model == null || model.isBlank() ? "?" : model)
                + (tokenStatus == null || tokenStatus.isBlank() ? "" : " | " + tokenStatus)
                + " | " + (sessionLabel == null || sessionLabel.isBlank() ? "" : sessionLabel)
                + " | /exit 退出 /compact 压缩 /model 切模型";
        return color ? DIM + text + RESET : text;
    }

    /** 工具事件行(绿色整行)。 */
    public static String toolLine(boolean color, String line) {
        return color ? GREEN + line + RESET : line;
    }

    /** 是否启用 ANSI:JCC_ANSI=0/false 或 NO_COLOR 存在 → false;默认 true(依赖现代终端)。 */
    public static boolean enabled() {
        String jccAnsi = System.getenv("JCC_ANSI");
        if ("0".equals(jccAnsi) || "false".equalsIgnoreCase(jccAnsi)) {
            return false;
        }
        return System.getenv("NO_COLOR") == null;
    }
}