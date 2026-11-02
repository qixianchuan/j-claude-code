package dev.jclaudecode.tui;

import java.util.ArrayList;
import java.util.List;

/**
 * 全屏布局纯函数(ADR-008 §2):UiState → 屏幕行缓冲;与上一帧逐行 diff 输出变化行。
 * 布局:首行 header;末行输入行;倒数第二行状态栏(保留槽位);中间消息区(可滚动,scroll 单位:行)。
 * 单测友好:不触碰终端。
 *
 * <p><b>不变量(下游 {@code Fullscreen} 强依赖)</b>:
 * {@link #compose(int, int, UiState, boolean)} 及其重载<b>必须始终返回恰好 {@code height} 行</b>,
 * 且<u>末行固定为输入行</u>。原因是 {@code Fullscreen} 用
 * {@code ESC[row;1H ESC[2K <content>} 逐行定位重写:行数少于 height 时底部残留旧内容,
 * 多于 height 时行号越界、终端把多余内容顶到屏幕外并造成滚动错乱。
 * 因此本类在返回前会做一次"对齐":超产的部分截掉,不足的补空行(见 compose 尾部)。
 * 新增渲染分支时务必保持这个契约,否则表现为"画面错位"而非报错,很难定位。
 *
 * <p><b>为什么是纯函数</b>:入参只有 (height, width, state, ansi, palette),
 * 不读写任何静态/实例状态,不碰终端。这样布局逻辑可以在单测里直接断言行内容与行数,
 * 不必启动 pseudo-terminal;也让"渲染"与"IO"彻底分离——
 * 本类只产出字符串,输出时机与转义序列由 {@code Fullscreen} 负责。
 *
 * <p><b>协作方</b>:{@link UiState}(输入状态快照)、{@link Palette}(主题色)、
 * {@link Tui}(ANSI 常量与 {@link Tui#stripAnsi(String)})、
 * {@code Fullscreen}(调用方,负责定位输出)。
 */
public final class Layout {

    /** 工具面板最多占用的行数(超出部分不渲染,避免挤爆消息区)。 */
    private static final int MAX_PANEL_ROWS = 6;

    /** 高亮缓存条目上限:不封顶的话,长会话里缓存随块数无界增长。 */
    private static final int HIGHLIGHT_CACHE_MAX_ENTRIES = 200;

    /**
     * 助手块高亮缓存:键 = 块内容(join 后),值 = 高亮结果;LRU,超上限淘汰最旧。
     * 以内容为键而不是块引用,是因为 {@link UiState.Block} 的 {@code lines} 是可变 List
     * (流式追加),record 身份不变而内容在变,按引用缓存会让流式块拿到过期结果。
     * 流式块内容每次追加都变 → join 结果变 → 自然未命中,无需特判。
     *
     * <p><b>线程约定</b>:{@code compose} 只在主线程渲染临界区
     * ({@code Fullscreen} 的 {@code synchronized (state)})内被调,普通 LinkedHashMap 即可;
     * 若将来有多线程调用方,需换成并发结构。
     *
     * <p>用全限定名而非 import:本文件顶部 import 区曾被并发进程回写覆盖,
     * 全限定名可避免再次出现"编译找不到 Map/LinkedHashMap"。
     */
    private static final java.util.Map<String, String> HIGHLIGHT_CACHE =
            new java.util.LinkedHashMap<>(128, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(java.util.Map.Entry<String, String> eldest) {
                    return size() > HIGHLIGHT_CACHE_MAX_ENTRIES;
                }
            };

    /** 仅供单测观察缓存条目数;生产代码勿用。 */
    static int highlightCacheSize() {
        return HIGHLIGHT_CACHE.size();
    }

    /** 仅供单测读取缓存上限;生产代码勿用。 */
    static int highlightCacheCapacity() {
        return HIGHLIGHT_CACHE_MAX_ENTRIES;
    }

    /**
     * 一帧渲染结果。
     *
     * @param rows         屏幕行缓冲;契约上长度恒等于 compose 的 {@code height} 入参
     * @param changedStart 变化起始行(预留给"区间重绘"优化;当前实现恒为 0,
     *                     即由 {@link #diff(Frame, Frame)} 逐行比较决定重绘范围)
     */
    public record Frame(List<String> rows, int changedStart) {
    }

    /**
     * 行差分:比较上一帧与当前帧,返回需要重写的行(cursor 定位输出序列,整行重写,超简单)。
     *
     * <p><b>为什么除了"比较共有行"还要补发新增行</b>:见方法内注释——
     * 终端变高(resize)后,新增的那些行此前从未输出过,屏幕上对应位置是空白
     * (甚至是上一屏的残留),必须补发,否则它们永远是空白(审查 round 28 修复)。
     *
     * <p><b>边界行为</b>:
     * <ul>
     *   <li>{@code previous == null}(首帧):输出全部行;</li>
     *   <li>{@code current} 比 {@code previous} 短(终端变矮):多出来的行不产生 Diff。
     *       这是安全的,因为 {@code Fullscreen} 在 resize 时会先清屏并置脏标记,
     *       下一帧按新尺寸从头渲染;</li>
     *   <li>内容相同的行不产生 Diff,这是差分渲染省 IO 的主要来源。</li>
     * </ul>
     *
     * @param previous 上一帧;首帧传 {@code null}
     * @param current  当前帧
     * @return 需要重写的行列表,按行号升序;无变化时为空列表(永不返回 {@code null})
     */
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

    /**
     * 一条待重写的行。
     *
     * @param row     行号(0 基;调用方输出时需 +1,因为 ANSI 光标定位是 1 基)
     * @param content 该行的完整内容(已按列宽截断/补齐,可直接整行重写)
     */
    public record Diff(int row, String content) {
    }

    private Layout() {
    }

    /**
     * 渲染一帧(默认主题)。
     *
     * @param height 终端行数;必须 &gt; 0。过小(如 1、2)时消息区会被压成 0 行,
     *               但契约上仍返回恰好 {@code height} 行
     * @param width  终端列数;每行会被截断/补齐到该显示宽度
     * @param state  状态快照(调用方应在持锁状态下传入,见 {@code Fullscreen})
     * @param ansi   是否输出 SGR 颜色;{@code false} 时产出纯文本
     * @return 帧;不变量:行数恒等于 {@code height},末行为输入行
     */
    public static Frame compose(int height, int width, UiState state, boolean ansi) {
        return compose(height, width, state, ansi, Palette.defaults());
    }

    /**
     * 带主题渲染(SP2c):区块色/工具面板/弱化文本按 palette 取色。
     *
     * <p><b>不变量</b>:返回帧的行数<u>恒等于</u> {@code height},且末行固定为输入行。
     * 中间区域按"header 1 行 + 工具面板 N 行 + 消息区剩余行 + 状态栏 1 行(保留槽位)+ 输入行 1 行"分配,
     * 状态栏是保留行、不参与消息区滚动,绝不覆盖消息内容;
     * 面板或高度挤压导致的超产/不足会在返回前统一对齐,详见类注释。
     *
     * <p><b>ANSI 处理</b>:颜色通过 {@link #emit(boolean, String, String)} 包一层
     * SGR 前缀 + {@link Tui#RESET} 后缀;{@code ansi=false} 或 palette 给出空色码时
     * 直接返回原文本(纯文本降级,便于 {@code NO_COLOR} 环境与单测断言)。
     * 每个可见行都会再过一次 {@link #truncate(String, int)}——即使内容中已含
     * 模型输出的转义序列,也会被正确计量并在截断处补 {@link Tui#RESET},
     * 防止颜色泄漏到后续行。
     *
     * <p><b>滚动边界</b>:{@code state.scroll == Integer.MAX_VALUE} 被当作"滚到底"哨兵
     * (因为追加区块时无法预知总行数),会钳到 {@code scrollMax};
     * 其余取值直接钳到 {@code [0, scrollMax]}。
     *
     * @param height  终端行数;必须 &gt; 0
     * @param width   终端列数
     * @param state   状态快照;读 {@code blocks / toolEvents / panelOpen / scroll / input /
     *                cursor / busy / model / session / tokenStatus / notice / permissionText}
     * @param ansi    是否输出 SGR 颜色
     * @param palette 主题色板;为 {@code null} 会在取色处抛 {@link NullPointerException}
     * @return 帧;不变量:行数恒等于 {@code height},末行为输入行
     */
    public static Frame compose(int height, int width, UiState state, boolean ansi, Palette palette) {
        List<String> rows = new ArrayList<>(height);
        // 状态栏(首行)
        // goal 进度常驻段(notes/351,轮26):目标模式进行中时首行显示 第N/M 轮,空=不占位
        String goalSeg = state.goalStatus == null || state.goalStatus.isBlank() ? "" : " | [" + state.goalStatus + "]";
        // R544(P3-4)：L241 已先判 null，本行旧写法直接 .isBlank() —— 同一字段两种口径，
        // 置 null 就是 NPE 直接打碎渲染（而 render 在事件循环里）。
        String header = "jcc | " + model(state.model)
                + (state.tokenStatus == null || state.tokenStatus.isBlank()
                        ? "" : " | " + state.tokenStatus)
                + " | " + state.session + (state.busy ? " | ⏳ 运行中" : "") + goalSeg;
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

        // 消息区(height-3-panelRows 行):除 header/输入行外,还必须为状态栏保留 1 行固定槽位。
        // 若按 height-2-panelRows 分配,消息区恰好填满 1..height-2 后状态栏只能强改其中一行,
        // 滚到底时最新正文会被顶掉(探针实测:L19 永久不可见;height=4 时甚至顶掉 header)。
        int messageRows = Math.max(0, height - 3 - panelRows);
        List<String> messageLines = new ArrayList<>();
        for (UiState.Block block : state.blocks) {
            String color = "你".equals(block.title()) ? palette.userColor() : palette.assistantColor();
            messageLines.add(emit(ansi, color, "┌─ " + block.title()));
            if (ansi && !"你".equals(block.title())) {
                // 助手块整块高亮(notes/45 D5):围栏可能跨行,先 join 再高亮再按行拆分;
                // 高亮自带 SGR,不再包外层区块色,避免内层 RESET 截断外层颜色
                String joined = String.join("\n", block.lines());
                // 缓存以内容为键:旧块每帧内容不变直接命中,TUI 每次按键重渲染时不再重算高亮;
                // 流式进行中的块内容在变,join 结果变,缓存自然未命中
                String highlighted = HIGHLIGHT_CACHE.get(joined);
                if (highlighted == null) {
                    highlighted = MarkdownHighlighter.highlight(joined, palette);
                    HIGHLIGHT_CACHE.put(joined, highlighted);
                }
                for (String line : highlighted.split("\n", -1)) {
                    messageLines.add(line.isEmpty() ? " " : line);
                }
            } else {
                for (String line : block.lines()) {
                    messageLines.add(line.isEmpty() ? " " : line);
                }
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

        // 状态栏(固定槽位,紧跟消息区之后):模型名 + token状态 + 工具耗时 + 消息/压缩计数
        // (notes/54 D3 / notes/55 D2)。作为保留行参与分配,绝不覆盖消息内容。
        String model = model(state.model);
        String tokenInfo = state.tokenStatus == null || state.tokenStatus.isBlank() ? "" : " " + state.tokenStatus;
        String toolTime = state.toolDurationMs > 0 ? " [tool:" + state.toolDurationMs + "ms]" : "";
        String counts = " [msg:" + state.messageCount + " compact:" + state.compactionCount + "]";
        rows.add(truncate(model + tokenInfo + toolTime + counts, width));

        // 输入行(R458:含换行时按多行渲染,光标 ▌ 落在光标所在行)。
        // 先构建输入行列表,再据此对齐消息区(输入区占 N 行时消息区让出 N-1 行),
        // 保持 Frame 总行数恒等于 height 的不变量。
        String inputPrefix = Tui.stripAnsi(state.notice.isEmpty()
                ? (state.busy ? "(运行中,ENTER 稍候)" : "你> ") : state.notice);
        java.util.List<String> inputRows = new java.util.ArrayList<>();
        if (state.notice.isEmpty() && state.input.contains("\n")) {
            int cursor = Math.max(0, Math.min(state.cursor, state.input.length()));
            String[] lines = state.input.split("\n", -1);
            int cursorLine = (int) state.input.substring(0, cursor).chars().filter(c -> c == '\n').count();
            int consumed = 0;
            for (int i = 0; i < lines.length; i++) {
                StringBuilder row = new StringBuilder(i == 0 ? inputPrefix : "  ");
                String lineText = lines[i];
                if (i == cursorLine && cursor >= 0) {
                    int col = Math.max(0, Math.min(cursor - consumed, lineText.length()));
                    row.append(lineText, 0, col).append('▌');
                    if (col < lineText.length()) {
                        row.append(lineText.substring(col));
                    }
                } else {
                    row.append(lineText);
                }
                consumed += lineText.length() + 1; // +1:换行符
                inputRows.add(truncate(row.toString(), width));
            }
        } else {
            StringBuilder inputRow = new StringBuilder(inputPrefix);
            if (state.notice.isEmpty()) {
                inputRow.append(state.input);
                if (state.cursor >= 0 && state.cursor <= state.input.length()) {
                    inputRow.insert(inputRow.length() - (state.input.length() - state.cursor), "▌");
                }
            }
            inputRows.add(truncate(inputRow.toString(), width));
        }

        // 审查 §2.20(round 490):输入行数必须先夹住,否则帧会超过 height。
        // 括号粘贴一段几十行的代码时 inputRows 可以远多于终端高度,
        // 于是 beforeInput 被压成 0、rows 被清空,最后 addAll(inputRows) 让总行数 > height
        // —— 调用方按绝对行号 ESC[row;1H 输出越界行号,整屏被顶出去。
        // 只保留靠近光标的尾部若干行(最后几行才是用户正在敲的),至少给消息/提示留 1 行。
        int maxInputRows = Math.max(1, height - 1);
        if (inputRows.size() > maxInputRows) {
            inputRows = new ArrayList<>(inputRows.subList(inputRows.size() - maxInputRows, inputRows.size()));
        }

        // 对齐消息区:留出输入区行数
        int beforeInput = Math.max(0, height - inputRows.size());
        if (rows.size() > beforeInput) {
            rows.subList(beforeInput, rows.size()).clear();
        }
        while (rows.size() < beforeInput) {
            rows.add(truncate("", width));
        }

        // 权限/斜杠提示行(SP2b/SP2c):占用输入区上一行的槽位,保持总行数=height;权限优先。
        // 不能再往下多占一行:消息区与状态栏都是保留行,再覆盖就会吞消息。
        String hint = state.permissionText;
        if (hint.isEmpty() && !state.busy && state.input.startsWith("/") && !state.input.equals("/")) {
            hint = "斜杠命令: /exit 退出   /compact 压缩   /model [名] 切模型   /theme [default|plain]";
        }
        if (!hint.isEmpty() && rows.size() >= 1) {
            rows.set(rows.size() - 1, truncate(emit(ansi, palette.toolColor(), hint), width));
        }

        rows.addAll(inputRows);
        return new Frame(rows, 0);
    }

    /**
     * 主题化输出:色码空或 ansi=false 时不加 SGR。
     *
     * @param ansi  是否启用颜色
     * @param color SGR 前缀(如 {@link Tui#CYAN});可为 {@code null} 或空串表示"不着色"
     * @param text  待着色文本
     * @return 着色后文本(含 {@link Tui#RESET} 收尾),或原文本
     */
    private static String emit(boolean ansi, String color, String text) {
        if (!ansi || color == null || color.isEmpty()) {
            return text;
        }
        return color + text + Tui.RESET;
    }

    /**
     * 状态栏里的模型名占位:空白时显示 "?"。
     *
     * @param model 模型名;可为 {@code null}
     * @return 去空白后的模型名,空白则 {@code "?"}
     */
    private static String model(String model) {
        return model.isBlank() ? "?" : model;
    }

    /**
     * 按显示宽度截断(不足补空格)。
     *
     * <p>ANSI 转义序列不计入可见宽度;若原文含 SGR 且被截断,补 {@link Tui#RESET} 闭合,
     * 否则颜色会泄漏到后续所有行。
     *
     * <p><b>宽度计量规则</b>(见 {@link #charWidth(int)}):
     * <ul>
     *   <li>组合附加符号(含变体选择符 U+FE00–U+FE0F)—— <b>0 列</b>;</li>
     *   <li>CJK 及更宽的东亚字符(码点 &gt; U+2E7F)—— <b>2 列</b>;</li>
     *   <li>增补平面字符(码点 &gt; U+FFFF,主要是 emoji)—— <b>2 列</b>;</li>
     *   <li>其余 —— 1 列;</li>
     *   <li>ANSI 转义序列(CSI / OSC)—— 整段跳过,不计宽度。</li>
     * </ul>
     * 只做"整字符粒度"的截断:某个字符(如 2 列汉字)放不下时整体丢弃,
     * 不会切成半个字符,因此返回值的显示宽度恒 {@code <= width}。
     *
     * @param text  原文;可为 {@code null}(返回 {@code ""})
     * @param width 目标显示列数;{@code <= 0} 时返回 {@code ""}
     * @return 显示宽度恰为 {@code width} 的行(不足补空格);含 SGR 时以 {@link Tui#RESET} 收尾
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
            if (cp == '\t') {
                // TAB 展开到下一个 8 列制表位(终端行为);放不下就补到 width 为止。
                // 审查 §3.2(round 508):不展开的话终端会自行推进,行宽超出 width → 自动换行
                // → 其余按绝对行号定位的行整体错位。
                int stop = Math.min(8 - (w % 8), width - w);
                if (stop > 0) {
                    sb.append(" ".repeat(stop));
                    w += stop;
                }
                i++;
                if (w >= width) {
                    break;
                }
                continue;
            }
            int cw = charWidth(cp);
            if (cw == 0 && (cp < 0x20 || cp == 0x7F)) {
                // 其余 C0/DEL:不占列也不输出(CR 会回到行首破坏绝对行号定位)
                i++;
                continue;
            }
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

    /**
     * 计算一行的可见显示宽度:与 {@link #truncate} <b>同一套</b>计量规则
     * (ANSI 不计宽、组合符 0 列、CJK 与 emoji 2 列)。
     *
     * <p>为什么单独抽出来:测试要断言"每行宽度恰好等于 width"。若测试自己重写一遍
     * 宽度算法,就等于用另一套规则验证这一套 —— 两边一起改错时依然全绿。
     *
     * @param text 一行文本(可含 ANSI 转义序列)
     * @return 可见列数
     */
    static int displayWidth(String text) {
        if (text == null) {
            return 0;
        }
        int w = 0;
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == ESC) {
                i = ansiSequenceEnd(text, i);
                continue;
            }
            int cp = text.codePointAt(i);
            w += charWidth(cp);
            i += Character.charCount(cp);
        }
        return w;
    }

    /** ESC 控制字符:ANSI 转义序列的引导字节,宽度计量时必须整段跳过。 */
    private static final char ESC = 0x1B;

    /**
     * 返回从 start 起的 ANSI 转义序列结束下标(不含)。
     *
     * @param text  原文
     * @param start ESC 所在下标
     * @return 序列结束后的下标(即下一个普通字符的位置);序列残缺时返回 {@code text.length()}
     */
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

    /**
     * 单个码点的显示列宽:组合符号 0 列,CJK/增补平面 2 列,其余 1 列。
     *
     * <p>这是终端宽度计量的近似实现:未查 East Asian Width 表,
     * 而是用 {@code codePoint > 0x2E7F} 一刀切判定 CJK。优点是零依赖、够快;
     * 代价是个别字符(如全角标点、希伯来文组合标记)可能判偏差 1 列。
     * 对本项目"保证行数与大致对齐"的目标可以接受。
     *
     * @param codePoint Unicode 码点
     * @return 该码点占的终端列数(0 / 1 / 2)
     */
    private static int charWidth(int codePoint) {
        if (codePoint < 0x20 || codePoint == 0x7F) {
            // C0 控制符与 DEL:终端不占可见列(审查 §3.2,round 508)。
            // 关键的是 TAB(0x09):终端把它推进到下一个 8 列制表位,若按 1 列计,行会被
            // 补到 width 却实际更宽 → 自动换行 → 其余按绝对行号定位的行整体错位。
            // TAB 由 truncate 展开成空格;其余控制符(含 CR)在 truncate 里丢弃。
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
        if (isBmpEmojiPresentation(codePoint)) {
            return 2; // BMP 内"默认按 emoji 呈现"的字符,现代终端按 2 列渲染
        }
        return codePoint > 0x2E7F ? 2 : 1; // CJK 宽字符近似
    }

    /**
     * BMP 内 <b>Emoji_Presentation = Yes</b> 的码点区间(审查 §2.25,round 490)。
     *
     * <p><b>为什么需要它</b>:上面的 {@code codePoint > 0xFFFF} 只覆盖了增补平面,
     * 而 {@code ⏳}(U+23F3)、{@code ✨}(U+2728)、{@code ✅}(U+2705) 这类
     * 常用符号在 BMP 内、却按 2 列渲染。TUI 的 busy 指示就是 {@code ⏳},
     * 少算 1 列会让该行比 width 多 1 列 → 终端自动换行 → 其余按绝对行号定位的
     * 行<b>整体错位</b>(流式输出期间每帧都发生)。
     *
     * <p><b>为什么不能用 {@code 0x2600~0x27BF} 一刀切</b>:那片区间里大量字符是
     * East Asian <b>Ambiguous</b>(如 {@code ⚠} U+26A0、{@code ✓} U+2713、
     * {@code ★} U+2605),多数终端按 1 列渲染。把它们判成 2 列只是把错位
     * 换到另一处 —— 权限提示行里的 {@code ⚠} 就会开始错位。
     * 所以这里只收"默认 emoji 呈现"的那些,歧义宽度维持 1 列。
     */
    private static boolean isBmpEmojiPresentation(int codePoint) {
        for (int i = 0; i < BMP_EMOJI_RANGES.length; i += 2) {
            if (codePoint >= BMP_EMOJI_RANGES[i] && codePoint <= BMP_EMOJI_RANGES[i + 1]) {
                return true;
            }
        }
        return false;
    }

    /** {@link #isBmpEmojiPresentation} 的区间表,成对存放 [起始, 结束]。 */
    private static final int[] BMP_EMOJI_RANGES = {
            0x231A, 0x231B, 0x23E9, 0x23EC, 0x23F0, 0x23F3, 0x23F8, 0x23FA,
            0x25FD, 0x25FE, 0x2614, 0x2615, 0x2648, 0x2653, 0x267F, 0x267F,
            0x2693, 0x2693, 0x26A1, 0x26A1, 0x26AA, 0x26AB, 0x26BD, 0x26BE,
            0x26C4, 0x26C5, 0x26CE, 0x26CE, 0x26D4, 0x26D4, 0x26EA, 0x26EA,
            0x26F2, 0x26F3, 0x26F5, 0x26F5, 0x26FA, 0x26FA, 0x26FD, 0x26FD,
            0x2705, 0x2705, 0x270A, 0x270B, 0x2728, 0x2728, 0x274C, 0x274C,
            0x274E, 0x274E, 0x2753, 0x2755, 0x2757, 0x2757, 0x2795, 0x2797,
            0x27B0, 0x27B0, 0x27BF, 0x27BF, 0x2B1B, 0x2B1C, 0x2B50, 0x2B50,
            0x2B55, 0x2B55,
    };
}