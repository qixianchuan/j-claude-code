package dev.jclaudecode.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;

/**
 * REPL 输入历史(notes/281 G50,round 344):交互输入逐条追加到 ~/.jcc/history,
 * 供 {@code /history} 回看最近记录。fail-soft:历史读写失败不影响主流程
 * (历史是便利品,不是关键路径);{@link #disabled()} 实例(headless/测试/12 参
 * 旧签名)为零操作。
 *
 * <p>设计取舍:采用"持久化 + /history 命令"而非 jline ConsoleReader——pom 仅有
 * jline-terminal(无 jline-reader),新增依赖违背零成本原则;且 runRepl 的
 * BufferedReader 注入测试面(CliReplTest 多处 StringReader)保持不变。
 */
final class InputHistory {

    /** /history 默认展示条数。 */
    static final int DEFAULT_RECENT = 20;

    private final Path file;

    /** 包私有(round 344):测试同包注入临时历史文件路径。 */
    InputHistory(Path file) {
        this.file = file;
    }

    /** 默认历史文件:~/.jcc/history。 */
    static InputHistory defaultHistory() {
        return new InputHistory(Path.of(System.getProperty("user.home"), ".jcc", "history"));
    }

    /** 零操作实例:headless/测试路径(12 参 runRepl 旧签名)不落任何文件。 */
    static InputHistory disabled() {
        return new InputHistory(null);
    }

    /** 追加一条输入;目录不存在自动创建,任何 IO 失败静默跳过。 */
    void append(String line) {
        if (file == null || line == null || line.isBlank()) {
            return;
        }
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, line + System.lineSeparator(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) {
            // 历史是便利品:写失败不影响对话主流程
        }
    }

    /**
     * 最近 {@code n} 条记录(时间正序);文件不存在或读失败返回空列表。
     *
     * @param n 最多返回条数;n&lt;=0 返回空
     * @return 最多 n 条的历史行
     */
    List<String> recent(int n) {
        if (file == null || n <= 0) {
            return List.of();
        }
        try {
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            int from = Math.max(0, lines.size() - n);
            return List.copyOf(lines.subList(from, lines.size()));
        } catch (IOException e) {
            return List.of();
        }
    }
}
