package dev.jclaudecode.tui;

import org.jline.utils.NonBlockingReader;

import java.io.IOException;

/**
 * 全屏 TUI 键解析(ADR-008 §1):把 JLine raw 输入流解析为逻辑键。
 * 覆盖:字符(含 UTF-8)、Enter、Backspace、方向/翻页(ESC 序列)、Ctrl+C/L、Tab、ESC。
 * 单测友好:输入接 NonBlockingReader。
 *
 * <p><b>为什么需要"超时"而不是阻塞读</b>:全屏循环是单线程的——主线程既要读键,
 * 又要在 worker 跑任务时持续渲染(显示流式输出、响应 Ctrl+C)。
 * 若 {@code read} 阻塞,模型输出就无法刷新到屏幕上。
 * 因此 {@link #read(NonBlockingReader)} 用 {@code reader.read(TIMEOUT_MS)} 带超时读取,
 * 超时({@code -2})与 EOF({@code -1})都返回 {@code null},
 * 让 {@code Fullscreen} 把"没按键"当成一次正常的渲染心跳。
 *
 * <p><b>转义序列解析:为什么必须区分 CSI 与 SS3</b>。方向键等"扩展键"在不同终端/
 * 不同模式下有<u>两种</u>不同的编码:
 * <ul>
 *   <li><b>CSI</b>({@code ESC [}):光标键的"ANSI 标准"形式,如 {@code ESC [ A} 是上箭头。
 *       这是 DEC VT 终端在<u>光标键应用模式</u>(DECCKM)下的输出,也是绝大多数现代终端
 *       (xterm、Windows Terminal、iTerm2)的默认行为。</li>
 *   <li><b>SS3</b>({@code ESC O}):同一批键的"应用模式"短形式,如 {@code ESC O A}。
 *       xterm 在 DECCKM 置位且处于特定 keypad 模式时会输出 SS3;
 *       一些远端终端、screen/tmux 转发、以及部分老终端也走这条路。</li>
 * </ul>
 * 二者的<u>终止字母相同</u>(A/B/C/D 都是上/下/右/左),区别只在前缀是 {@code [} 还是 {@code O}。
 * 若不区分,就会把 {@code ESC O A} 误判成"ESC 键 + 字符 O + 字符 A"三连击——
 * 表现为按上箭头却在输入框里插入 {@code "OA"}。因此这里先读第二个字节,
 * 按 {@code [} / {@code O} 分派到两套解析分支。
 *
 * <p><b>协作方</b>:{@code Fullscreen}(唯一调用方),{@code org.jline.utils.NonBlockingReader}。
 */
public final class Keys {

    /** 读键超时(毫秒):超时即认为"本轮无输入",让出控制权给渲染循环。 */
    private static final short TIMEOUT_MS = 100;

    /**
     * 逻辑键类型。
     *
     * <p>{@code CHAR} 之外的类型 {@link Key#code()} 恒为 0(无附加信息);
     * {@code CHAR} 的 {@code code()} 是 Unicode 码点(可能 &gt; 0xFFFF,如 emoji)。
     */
    public enum Type { CHAR, ENTER, BACKSPACE, DELETE, UP, DOWN, PAGE_UP, PAGE_DOWN, LEFT, RIGHT, HOME, END, TAB, CTRL_C, CTRL_L, CTRL_U, ESC, IGNORE, ALT_ENTER, PASTE }

    /**
     * 一个逻辑键。
     *
     * @param type 键类型
     * @param code 仅 {@link Type#CHAR} 有意义:字符的 Unicode 码点;其余类型为 0
     * @param payload 仅 {@link Type#PASTE} 有意义:括号粘贴的完整文本(R459;可含换行/emoji)
     */
    public record Key(Type type, int code, String payload) {

        /** 两参构造(payload 为 null)——既有调用点零改动。 */
        public Key(Type type, int code) {
            this(type, code, null);
        }

        /**
         * 构造字符键。
         *
         * @param code 字符的 Unicode 码点
         * @return 类型为 {@link Type#CHAR} 的键
         */
        public static Key charKey(int code) {
            return new Key(Type.CHAR, code);
        }
    }

    private Keys() {
    }

    /**
     * 读一个键;超时/EOF 返回 null。
     *
     * <p><b>边界行为</b>:
     * <ul>
     *   <li>无输入(超时)或流已关闭:返回 {@code null};</li>
     *   <li>读到 {@code ESC} 后,后续字节用同样的超时读取。若超时(用户在终端里
     *       单独按了 ESC 键),返回 {@link Type#ESC};若是 {@code [}/{@code O} 开头
     *       则继续解析为方向/翻页键;</li>
     *   <li>无法识别的 ESC 序列(未知终止字母):退化返回 {@link Type#ESC},
     *       而不是抛异常或吞掉——宁可当成"用户按了 ESC",也不能把残余字节当字符插入输入框;</li>
     *   <li>CR({@code 0x0D})与 LF({@code 0x0A})都判为 {@link Type#ENTER},
     *       因为不同终端的 Enter 键编码不一致;</li>
     *   <li>DEL({@code 0x7F})与 BS({@code 0x08})都判为 {@link Type#BACKSPACE},同理。</li>
     * </ul>
     *
     * @param reader JLine 非阻塞输入流(raw 模式下)
     * @return 解析出的键;本轮无输入时为 {@code null}
     * @throws IOException 底层读取失败(终端已关闭等)
     */
    public static Key read(NonBlockingReader reader) throws IOException {
        int c = reader.read(TIMEOUT_MS);
        if (c == -2 || c == -1) {
            // -2:超时(无键);-1:EOF
            return null;
        }
        if (c == 0x1b) { // ESC 开头:可能是单独 ESC 或 CSI/SS3 序列
            int c2 = readRest(reader);
            if (c2 == -1) {
                return new Key(Type.ESC, 0);
            }
            if (c2 == 0x0d || c2 == 0x0a) {
                // R458:Alt+Enter(部分终端/Windows Terminal 下发送 ESC CR)——输入框内换行
                return new Key(Type.ALT_ENTER, 0);
            }
            if (c2 == '[') {
                int c3 = readRest(reader);
                if (c3 == -1) {
                    return new Key(Type.ESC, 0);
                }
                // CSI 子集解析(notes/338 修 P1;第 17 批 §2.26 校准注释):
                // 实现的只是本仓终端实际会发的子集 —— ESC [ <数字/分号参数>? <终结字节>:
                //   - c3 为数字时收集 '0-9'/';' 参数,读到 '~' 按参数分派(1/7=Home,4/8=End,
                //     3=Delete,5/6=PgUp/PgDn,200=括号粘贴开头),其它终结符整段吞掉返回 IGNORE;
                //   - 无参数时按终结字母分派 A/B/C/D/H/F;
                //   - 含中间字节(0x20-0x2F)、'<'/'=' 等参数前缀或 c3 为 ';' 的形态不在支持范围:
                //     会在读到首个非参数/非 ';' 字节处返回 IGNORE,不完整吞掉整段序列。
                // 旧注释写成完整 CSI 语法(0x30-0x3F 参数 / 0x20-0x2F 中间 / 0x40-0x7E 终结),
                // 与实现不符;实测常见终端不发这些形态,故按现状校准注释而不扩实现。
                // 旧实现只认"单字节终结符",于是 ESC[3~ (Delete) 的 '3' 落进 default 被当成裸 ESC——
                // 非 busy 状态下裸 ESC 会直接退出应用,残下的 '~' 还会被当普通字符插进输入框。
                // 现在把参数字节整段吃掉,再按终结字节分派;无法识别的序列返回 IGNORE,
                // 不把数字等残字节漏进输入。
                if (c3 >= '0' && c3 <= '9') {
                    StringBuilder params = new StringBuilder().append((char) c3);
                    int next = readRest(reader);
                    while (next >= '0' && next <= '9' || next == ';') {
                        params.append((char) next);
                        next = readRest(reader);
                    }
                    if (next == '~') {
                        // R459:bracketed paste 开始序列 ESC[200~——收集到 ESC[201~ 为止,
                        // 内容(可含换行/emoji/类似序列的字面量)整体作为 PASTE payload
                        if ("200".equals(params.toString())) {
                            return collectPaste(reader);
                        }
                        return switch (params.toString()) {
                            case "1", "7" -> new Key(Type.HOME, 0);
                            case "4", "8" -> new Key(Type.END, 0);
                            case "3" -> new Key(Type.DELETE, 0);
                            case "5" -> new Key(Type.PAGE_UP, 0);
                            case "6" -> new Key(Type.PAGE_DOWN, 0);
                            default -> new Key(Type.IGNORE, 0);   // 如 ESC[2~(Insert)
                        };
                    }
                    return new Key(Type.IGNORE, 0);   // 带参但终结符不认识的序列整段吞掉
                }
                return switch (c3) {
                    case 'A' -> new Key(Type.UP, 0);
                    case 'B' -> new Key(Type.DOWN, 0);
                    case 'C' -> new Key(Type.RIGHT, 0);
                    case 'D' -> new Key(Type.LEFT, 0);
                    case 'H' -> new Key(Type.HOME, 0);
                    case 'F' -> new Key(Type.END, 0);
                    // HOME/END 的替代写法(部分终端用 ESC[1~/ESC[4~,已在上方按参数处理)
                    default -> new Key(Type.IGNORE, 0);
                };
            }
            if (c2 == 'O') { // SS3 方向键变体
                int c3 = readRest(reader);
                return switch (c3) {
                    case 'A' -> new Key(Type.UP, 0);
                    case 'B' -> new Key(Type.DOWN, 0);
                    case 'C' -> new Key(Type.RIGHT, 0);
                    case 'D' -> new Key(Type.LEFT, 0);
                    case 'H' -> new Key(Type.HOME, 0);
                    case 'F' -> new Key(Type.END, 0);
                    // 同 CSI:无法识别的序列整段丢弃,绝不退化成裸 ESC(那会直接退出应用)
                    default -> new Key(Type.IGNORE, 0);
                };
            }
            return new Key(Type.ESC, 0);
        }
        if (c == 0x0d || c == 0x0a) {
            return new Key(Type.ENTER, 0);
        }
        if (c == 0x7f || c == 0x08) {
            return new Key(Type.BACKSPACE, 0);
        }
        if (c == 0x09) {
            return new Key(Type.TAB, 0);
        }
        if (c == 0x03) {
            return new Key(Type.CTRL_C, 0);
        }
        if (c == 0x0c) {
            return new Key(Type.CTRL_L, 0);
        }
        if (c == 0x15) {
            return new Key(Type.CTRL_U, 0);
        }
        return Key.charKey(c);
    }

    /**
     * R459:收集括号粘贴内容直到 ESC[201~。流中断/超时(终端不支持完整包裹)时
     * 返回已收集部分——宁可丢尾巴也不能无限阻塞读循环。防失控上限 20 万字符。
     */
    private static Key collectPaste(NonBlockingReader reader) throws IOException {
        StringBuilder payload = new StringBuilder();
        while (payload.length() < 200_000) {
            int c = reader.read(TIMEOUT_MS);
            if (c == -1 || c == -2) {
                break; // EOF/超时:返回已收集部分
            }
            if (c == 0x1b) {
                int a = readRest(reader);
                if (a == '[') {
                    int b = readRest(reader), d = readRest(reader),
                        e = readRest(reader), f = readRest(reader);
                    if (b == '2' && d == '0' && e == '1' && f == '~') {
                        break; // 结束序列
                    }
                    // 未匹配的 ESC[ 序列原样保留进粘贴内容(字面量语义)
                    payload.append((char) c).append((char) a);
                    if (b != -1) { payload.append((char) b); }
                    if (d != -1) { payload.append((char) d); }
                    if (e != -1) { payload.append((char) e); }
                    if (f != -1) { payload.append((char) f); }
                    continue;
                }
            // 审查批次 9 严重 1:c 是解码后的**完整码点**,用 (char) 强转会截断成
            // 私用区乱码(U+1F600 → U+F600)。appendCodePoint 才会补全代理对。
            // 注意上方 ESC 分支里的 (char) 强转要保留:那些是 readRest 读到的原始
            // 字节(0..255),按字面量语义原样保留才是对的。
            payload.appendCodePoint(c);
                if (a != -1) { payload.append((char) a); }
                continue;
            }
            payload.append((char) c);
        }
        return new Key(Type.PASTE, 0, payload.toString());
    }

    /**
     * 序列后续字节;超时返回 -1(当作序列结束)。
     *
     * @param reader JLine 非阻塞输入流
     * @return 下一字节;超时或 EOF 返回 -1
     * @throws IOException 底层读取失败
     */
    private static int readRest(NonBlockingReader reader) throws IOException {
        return reader.read(TIMEOUT_MS);
    }
}
