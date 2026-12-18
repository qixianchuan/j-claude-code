package dev.jclaudecode.cli;

import java.io.PrintStream;

/**
 * 斜杠命令输出槽（§2.8 第二阶段）：同一命令 handler 同时产出两个槽位——
 * {@link #full()} 给多行通道（REPL 直接打印），{@link #notice()} 给单行通道（TUI notice）。
 *
 * <p>这样命令参数解析、副作用与摘要压缩都只在一处实现，REPL/TUI 只负责挑选自己的槽位；
 * 不再在两端各自 split + 拼相同摘要。
 *
 * @param full   完整多行输出
 * @param notice 单行摘要（可为空串，由调用方决定；工厂 {@link #of(String, String)} 保持原样）
 */
public record SlashOutput(String full, String notice) {

    public SlashOutput {
        full = full == null ? "" : full;
        notice = notice == null ? "" : notice;
    }

    /** 两个槽位相同的单行/短文本结果（无多行压缩的场景）。 */
    public static SlashOutput same(String text) {
        String s = text == null ? "" : text;
        return new SlashOutput(s, s);
    }

    /** 显式指定两个槽位（full 与 notice 可不同）。 */
    public static SlashOutput of(String full, String notice) {
        return new SlashOutput(full, notice);
    }

    /** REPL 通道：多行原文输出。 */
    public void printFull(PrintStream out) {
        out.println(full);
    }

    /** 首个非空行（用于单行摘要；无内容时返回空串）。 */
    public static String firstLine(String text) {
        if (text == null) {
            return "";
        }
        for (String line : text.split("\n", -1)) {
            if (!line.isBlank()) {
                return line.strip();
            }
        }
        return "";
    }

    /** 单行化并截断到 max 字符（notice 通道摘要用，超出加省略号）。 */
    public static String shortText(String text, int max) {
        String line = text == null ? "" : text.replace("\n", " ").replace("\r", " ").strip();
        return line.length() <= max
                ? line
                : dev.jclaudecode.tool.TruncateService.safeCut(line, max) + "…";
    }
}