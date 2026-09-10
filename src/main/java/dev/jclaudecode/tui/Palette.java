package dev.jclaudecode.tui;

/**
 * 全屏 TUI 主题(SP2c):区块/工具/状态色板,渲染层注入(便于单测与 /theme 切换)。
 * default = 现有配色(淡青用户/品红助手);plain = 无前景色(纯黑底白字,极简)。
 *
 * <p><b>设计取舍:为什么用 record 而不是枚举</b>。主题需要支持"运行时扩展与自定义"
 * (例如用户加一个高对比度主题),枚举会要求改源码;而 record 把四个色码当数据携带,
 * 新增主题只需新增一个工厂方法,渲染层完全不动。
 * 代价是没有编译期穷尽性检查,因此 {@link #fromEnv()} 对未知取值必须显式回落。
 *
 * <p><b>为什么色码是"字符串"而不是语义化枚举</b>:色码直接就是 SGR 序列前缀
 * (如 {@link Tui#CYAN}),渲染时拼 {@code 色码 + 文本 + Tui.RESET} 即可,
 * 零转换成本;空串表示"不着色",于是 {@code plain} 主题不需要渲染层写任何 if 分支。
 *
 * <p><b>注入而非全局读取</b>:主题由 {@code Fullscreen} 持有一份并显式传给
 * {@code Layout.compose},而不是让 Layout 内部读 {@code JCC_THEME}。
 * 这样同一个 Layout 可以在单测里同时渲染两套主题比对,
 * 也支持会话内 {@code /theme} 切换而不必改全局状态。
 *
 * <p><b>协作方</b>:{@link Tui}(色码常量来源)、{@link Layout}(渲染时读取)、
 * {@code Fullscreen}(持有当前主题并支持 {@code /theme} 切换)。
 *
 * @param userColor      用户区块前景色(SGR 前缀);空串表示不着色
 * @param assistantColor 助手区块前景色;空串表示不着色
 * @param toolColor      工具面板/提示行前景色;空串表示不着色
 * @param dim            弱化色,用于状态栏、分隔线等次要信息
 */
public record Palette(String userColor, String assistantColor, String toolColor, String dim) {

    /**
     * 默认主题:与 Tui 历史配色一致。
     *
     * @return 青色用户 / 品红助手 / 绿色工具 / 弱化灰 的色板
     */
    public static Palette defaults() {
        return new Palette(Tui.CYAN, Tui.MAGENTA, Tui.GREEN, Tui.DIM);
    }

    /**
     * 极简主题:去掉前景色,仅保留弱化(dim)层次。
     *
     * <p>用于 {@code NO_COLOR} 类场景或对颜色敏感的环境(如实录屏、某些 SSH 客户端)。
     * 注意 {@code dim} 仍保留——层次信息比颜色信息更重要,
     * 全去掉会让状态栏与正文混在一起难以分辨。
     *
     * @return 四个色码中前三个为空串的色板
     */
    public static Palette plain() {
        return new Palette("", "", "", Tui.DIM);
    }

    /**
     * 按环境变量 JCC_THEME 解析(default/plain;未知回落 default)。
     *
     * <p>取值比较前先 {@code strip()} 并忽略大小写,容忍用户写成
     * {@code " plain "} 或 {@code "PLAIN"};未设置该变量时也回落 default。
     *
     * @return {@code JCC_THEME=plain} 时为 {@link #plain()},否则 {@link #defaults()}
     */
    public static Palette fromEnv() {
        return fromName(System.getenv("JCC_THEME"));
    }

    /**
     * 按主题名解析(notes/296,round 360):settings.json 持久化与 env 共用的取值逻辑。
     * null/空白/未知值一律回落 {@link #defaults()}(与 fromEnv 历史行为一致)。
     *
     * @param name 主题名(default/plain,忽略大小写与首尾空白);可为 null
     * @return 对应色板;无法识别时 {@link #defaults()}
     */
    public static Palette fromName(String name) {
        if (name != null && "plain".equalsIgnoreCase(name.strip())) {
            return plain();
        }
        return defaults();
    }

    /**
     * 按项目 settings.json 解析(notes/296 D2,round 360):{@code theme} 字段优先于
     * JCC_THEME env(显式选择 &gt; 环境默认,与 permission 规则 settings&gt;默认 同哲学)。
     *
     * <p>fail-soft,永不阻断 TUI 启动:文件不存在/非法 JSON/无 theme 字段
     * → 回落 {@link #fromEnv()};theme 取值未知 → 按 {@link #fromName} 回落 {@link #defaults()}。
     *
     * @param settingsFile 项目 .jcc/settings.json 路径;可为 null(直接走 env)
     * @return 解析出的色板
     */
    public static Palette from(java.nio.file.Path settingsFile) {
        if (settingsFile == null || !java.nio.file.Files.isRegularFile(settingsFile)) {
            return fromEnv();
        }
        try {
            com.fasterxml.jackson.databind.JsonNode root = new com.fasterxml.jackson.databind.ObjectMapper()
                    .readTree(settingsFile.toFile());
            if (root == null || !root.hasNonNull("theme")) {
                return fromEnv();
            }
            return fromName(root.get("theme").asText());
        } catch (Exception e) {
            // 非法 JSON/读取失败:回落 env,不阻断启动(与 PermissionGate 解析容错同哲学)
            return fromEnv();
        }
    }
}
