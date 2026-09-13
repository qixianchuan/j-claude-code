package dev.jclaudecode.cli;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 审查 §2.23(round 490):环境变量里的数值必须容错解析。
 *
 * <p><b>要守的能力</b>:{@code Long.parseLong} 抛的是未检查异常,会一路穿透
 * REPL/TUI 主循环把进程打挂 —— 一个拼错的 {@code JCC_SESSION_MAX_LINES=abc}
 * 就让整个工具起不来,而报错信息还跟"环境变量"毫无关系,极难定位。
 */
class EnvNumberParsingTest {

    @Test
    void fallsBackOnGarbage() {
        assertEquals(500, Cli.parseLongOr("abc", 500));
        assertEquals(30, Cli.parseLongOr("3.5", 30));
        assertEquals(7, Cli.parseLongOr("0x10", 7));
        assertEquals(9, Cli.parseLongOr("", 9), "空串视为未设置");
        assertEquals(9, Cli.parseLongOr("   ", 9));
        assertEquals(9, Cli.parseLongOr(null, 9));
    }

    @Test
    void parsesValidValuesIncludingSurroundingSpace() {
        assertEquals(1200, Cli.parseLongOr("1200", 500));
        assertEquals(1200, Cli.parseLongOr("  1200  ", 500), "容忍前后空白");
        assertEquals(0, Cli.parseLongOr("0", 500));
    }

    @Test
    void intVersionClampsOverflow() {
        // 能放进 long 但超出 int 的值:夹到 int 边界,不能静默截断成负数
        assertEquals(Integer.MAX_VALUE, Cli.parseIntOr("9999999999", 3));
        assertEquals(Integer.MIN_VALUE, Cli.parseIntOr("-9999999999", 3));
        assertEquals(42, Cli.parseIntOr("42", 3));
        assertEquals(3, Cli.parseIntOr("oops", 3));
        // 连 long 都放不下的值按"配错了"处理,回落默认值
        assertEquals(3, Cli.parseIntOr("99999999999999999999", 3));
    }
}
