package dev.jclaudecode.tui;

import org.jline.utils.NonBlockingReader;

import java.io.IOException;

/**
 * 全屏 TUI 键解析(ADR-008 §1):把 JLine raw 输入流解析为逻辑键。
 * 覆盖:字符(含 UTF-8)、Enter、Backspace、方向/翻页(ESC 序列)、Ctrl+C/L、Tab、ESC。
 * 单测友好:输入接 NonBlockingReader。
 */
public final class Keys {

    private static final short TIMEOUT_MS = 100;

    public enum Type { CHAR, ENTER, BACKSPACE, UP, DOWN, PAGE_UP, PAGE_DOWN, LEFT, RIGHT, HOME, END, TAB, CTRL_C, CTRL_L, CTRL_U, ESC }

    public record Key(Type type, int code) {

        public static Key charKey(int code) {
            return new Key(Type.CHAR, code);
        }
    }

    private Keys() {
    }

    /** 读一个键;超时/EOF 返回 null。 */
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
            if (c2 == '[') {
                int c3 = readRest(reader);
                if (c3 == -1) {
                    return new Key(Type.ESC, 0);
                }
                return switch (c3) {
                    case 'A' -> new Key(Type.UP, 0);
                    case 'B' -> new Key(Type.DOWN, 0);
                    case 'C' -> new Key(Type.RIGHT, 0);
                    case 'D' -> new Key(Type.LEFT, 0);
                    case '5' -> { // ESC [ 5 ~  PageUp
                        readRest(reader);
                        yield new Key(Type.PAGE_UP, 0);
                    }
                    case '6' -> { // ESC [ 6 ~  PageDown
                        readRest(reader);
                        yield new Key(Type.PAGE_DOWN, 0);
                    }
                    case 'H' -> new Key(Type.HOME, 0);
                    case 'F' -> new Key(Type.END, 0);
                    default -> new Key(Type.ESC, 0);
                };
            }
            if (c2 == 'O') { // SS3 方向键变体
                int c3 = readRest(reader);
                return switch (c3) {
                    case 'A' -> new Key(Type.UP, 0);
                    case 'B' -> new Key(Type.DOWN, 0);
                    default -> new Key(Type.ESC, 0);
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

    /** 序列后续字节;超时返回 -1(当作序列结束)。 */
    private static int readRest(NonBlockingReader reader) throws IOException {
        return reader.read(TIMEOUT_MS);
    }
}