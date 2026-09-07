package dev.jclaudecode.tui;

import java.util.regex.Pattern;

/**
 * 区块式 UI(v0.3 SP1,notes/16):零依赖 ANSI 渲染纯函数集合。
 * - 每条消息一个区块:彩色标题行 + 内容 + 分隔线;工具行缩进块内;
 * - 状态行:模型 · token 用量 · 会话 · 斜杠命令提示;
 * - 模型输出先 stripAnsi 再回显(防转义序列破坏渲染,notes/16 D5);
 * - JCC_ANSI=0 / NO_COLOR → 纯文本降级(notes/16 D4)。
 *
 * <p><b>职责</b>:本类是"ANSI 工具方法集合"——只提供 SGR 常量、按开关着色的文本片段
 * (区块标题/分隔线/状态行/工具行)、以及 {@link #stripAnsi(String)} 清洗。
 * 它<u>不</u>负责屏幕布局与光标定位:全屏模式的行缓冲由 {@link Layout} 产出,
 * 输出由 {@code Fullscreen} 完成。也就是说,本类服务两种渲染形态:
 * 区块模式(顺序 print)与全屏模式(复用这里的常量与 stripAnsi)。
 *
 * <p><b>为什么"零依赖"</b>:不引第三方终端库,只用 {@code \u001B[...m} 转义序列。
 * 现代终端(含 Windows Terminal、macOS Terminal、绝大多数 Linux 终端)都支持 SGR,
 * 换来的是无额外依赖、可在单测里直接断言字符串;代价是不处理老式 terminfo 差异——
 * 这部分由 {@link #enabled()} 的开关和 {@code NO_COLOR} 约定兜底。
 *
 * <p><b>设计取舍:每个方法都收一个 {@code color} 开关</b>,而不是读全局配置。
 * 这样调用方可以在进程生命周期里决定一次 {@code Tui.enabled()} 并复用,
 * 也便于单测分别断言着色版与纯文本版输出。
 *
 * <p><b>协作方</b>:{@code Cli}(区块模式渲染)、{@link Layout} 与 {@link Palette}(全屏模式复用常量)。
 */
public final class Tui {

    /** SGR 复位:任何着色文本都应以它收尾,否则颜色会泄漏到后续输出。 */
    public static final String RESET = "\u001B[0m";
    /** SGR 加粗。 */
    public static final String BOLD = "\u001B[1m";
    /** SGR 弱化(用于状态栏、分隔线等次要信息)。 */
    public static final String DIM = "\u001B[2m";
    /** 青色:用户区块。 */
    public static final String CYAN = "\u001B[36m";
    /** 绿色:工具事件行。 */
    public static final String GREEN = "\u001B[32m";
    /** 黄色:告警提示(保留备用)。 */
    public static final String YELLOW = "\u001B[33m";
    /** 品红:助手区块。 */
    public static final String MAGENTA = "\u001B[35m";

    /**
     * 匹配 CSI 序列(ESC [ 参数 终止字母)。
     *
     * <p>这里只匹配最常见的 CSI 形式,不匹配 OSC(ESC ] ...)等其它序列族,
     * 因为模型输出里出现的主要是 SGR;{@link Layout#truncate(String, int)} 内部另有
     * 更完整的序列识别用于宽度计量。
     */
    private static final Pattern ANSI = Pattern.compile("\u001B\\[[0-9;?]*[a-zA-Z]");

    private Tui() {
    }

    /**
     * 剔除 ANSI 转义序列(模型输出/工具预览使用,notes/16 D5)。
     *
     * @param text 原文;可为 {@code null}(返回 {@code ""})
     * @return 去掉 CSI 序列后的纯文本
     */
    public static String stripAnsi(String text) {
        return text == null ? "" : ANSI.matcher(text).replaceAll("");
    }

    /**
     * 用户消息区块标题行。
     *
     * @param color 是否着色
     * @return {@code "┌─ 你"}(着色版带青色前缀与 {@link #RESET} 后缀)
     */
    public static String userHeader(boolean color) {
        return color ? CYAN + "┌─ 你" + RESET : "┌─ 你";
    }

    /**
     * 助手消息区块标题行。
     *
     * @param color 是否着色
     * @return {@code "┌─ jClaudeCode"}(着色版带品红前缀与 {@link #RESET} 后缀)
     */
    public static String assistantHeader(boolean color) {
        return color ? MAGENTA + "┌─ jClaudeCode" + RESET : "┌─ jClaudeCode";
    }

    /**
     * 区块尾分隔线。
     *
     * @param color 是否着色
     * @return {@code "└──────"}(着色版带弱化前缀与 {@link #RESET} 后缀)
     */
    public static String sep(boolean color) {
        return color ? DIM + "└──────" + RESET : "└──────";
    }

    /**
     * 状态行:模型 · token 用量 · 会话 · 命令提示(notes/16 D3)。
     *
     * <p>三个入参均按"空白即省略"处理:{@code null} 或全空白时该段(连同分隔符)不出现,
     * 模型段则退化为 {@code "?"}。这样在无 token 统计的 provider 下不会渲染出空的 {@code " | "}。
     *
     * @param color        是否着色
     * @param model        模型名;空白时显示 {@code "?"}
     * @param tokenStatus  token 用量文本;空白时整段省略
     * @param sessionLabel 会话短标签;空白时整段省略
     * @return 状态行文本
     */
    public static String footer(boolean color, String model, String tokenStatus, String sessionLabel) {
        String text = "模型: " + (model == null || model.isBlank() ? "?" : model)
                + (tokenStatus == null || tokenStatus.isBlank() ? "" : " | " + tokenStatus)
                + " | " + (sessionLabel == null || sessionLabel.isBlank() ? "" : sessionLabel)
                + " | /exit 退出 /compact 压缩 /model 切模型";
        return color ? DIM + text + RESET : text;
    }

    /**
     * 工具事件行(绿色整行)。
     *
     * @param color 是否着色
     * @param line  事件文本(通常已 stripAnsi)
     * @return 着色版或原文
     */
    public static String toolLine(boolean color, String line) {
        return color ? GREEN + line + RESET : line;
    }

    /**
     * 是否启用 ANSI:JCC_ANSI=0/false 或 NO_COLOR 存在 → false;默认 true(依赖现代终端)。
     *
     * <p>优先级:显式关闭({@code JCC_ANSI=0})&gt; {@code NO_COLOR} 约定 &gt; 默认开启。
     * 只判断 {@code NO_COLOR} 是否<u>存在</u>而不判其值,遵循
     * <a href="https://no-color.org/">no-color.org</a> 的约定(存在即禁用,哪怕值为空或 "0")。
     *
     * @return 是否应输出 SGR 序列
     */
    public static boolean enabled() {
        String jccAnsi = System.getenv("JCC_ANSI");
        if ("0".equals(jccAnsi) || "false".equalsIgnoreCase(jccAnsi)) {
            return false;
        }
        return System.getenv("NO_COLOR") == null;
    }
}