package dev.jclaudecode.cli;

import dev.jclaudecode.llm.UsageTracker;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 双端命令面拉平(notes/380,阶段十一 G67)。
 *
 * <p>REPL 与 TUI 的命令本是两套代码,{@code /usage} {@code /mode} {@code /init} {@code /history}
 * 只有 REPL 有、{@code /help} {@code /theme} 只有 TUI 有。拉平的做法是把逻辑收敛到
 * {@link Cli} 的静态纯函数,两个前端只负责"多行输出 / 单行 notice"的呈现差异。
 * 本测试守护这些纯函数本身——它们是两端的唯一行为来源。
 */
class CommandParityTest {

    @TempDir
    Path cwd;

    @Test
    void normalizeThemeAcceptsOnlyKnownNames() {
        assertEquals("plain", Cli.normalizeTheme("plain"));
        assertEquals("default", Cli.normalizeTheme("DEFAULT"));
        assertEquals("plain", Cli.normalizeTheme("  Plain  "));
        assertNull(Cli.normalizeTheme("solarized"), "未知主题必须被拒绝,不能悄悄回落");
        assertNull(Cli.normalizeTheme(""));
        assertNull(Cli.normalizeTheme(null));
    }

    @Test
    void persistThemeWritesAndPreservesExistingFields() throws Exception {
        Path asset = cwd.resolve(".jclaudecode");
        Files.createDirectories(asset);
        Files.writeString(asset.resolve("settings.json"),
                "{\"systemAppend\": \"保留我\", \"permissions\": {\"allow\": [\"Bash(x)\"]}}");

        assertTrue(Cli.persistTheme(cwd, "plain"), "写入应成功");

        String written = Files.readString(asset.resolve("settings.json"));
        assertTrue(written.contains("\"theme\" : \"plain\""), "应写入 theme 字段: " + written);
        assertTrue(written.contains("保留我"), "read-modify-write 不得丢掉既有字段: " + written);
        assertTrue(written.contains("Bash(x)"), "既有嵌套字段也要保住: " + written);
    }

    @Test
    void persistThemeCreatesFileWhenMissing() throws Exception {
        assertTrue(Cli.persistTheme(cwd, "default"), "文件不存在时应创建");
        assertTrue(Files.isRegularFile(cwd.resolve(".jclaudecode").resolve("settings.json")));
    }

    @Test
    void historyNoticeSummarizesRecentInputs() throws Exception {
        Path file = cwd.resolve("history");
        dev.jclaudecode.cli.InputHistory history = new dev.jclaudecode.cli.InputHistory(file);
        history.append("第一条");
        history.append("第二条");
        history.append("第三条");

        String notice = Cli.historyNotice(history);

        assertTrue(notice.startsWith("最近 3 条"), notice);
        assertTrue(notice.contains("第一条") && notice.contains("第三条"), notice);
    }

    @Test
    void historyNoticeOnEmptyHistory() {
        dev.jclaudecode.cli.InputHistory empty =
                new dev.jclaudecode.cli.InputHistory(cwd.resolve("none.txt"));
        assertEquals("(暂无历史记录)", Cli.historyNotice(empty));
    }

    @Test
    void historyNoticeTruncatesLongEntriesToOneLine() {
        dev.jclaudecode.cli.InputHistory history =
                new dev.jclaudecode.cli.InputHistory(cwd.resolve("h2"));
        history.append("很长很长很长很长很长很长很长很长很长很长很长很长很长很长很长很长的输入");

        String notice = Cli.historyNotice(history);

        assertFalse(notice.contains("\n"), "单行通道不得含换行");
        assertTrue(notice.contains("…"), "超长条目应被截断: " + notice);
    }

    @Test
    void usageNoticeIsSingleLineAndMentionsPricingGap() {
        String notice = Cli.usageNotice(UsageTracker.shared());

        assertTrue(notice.startsWith("用量: 输入 "), notice);
        assertTrue(notice.contains("输出 ") && notice.contains("token"), notice);
        // 未配价格时明确说"未配单价",而不是显示 $0.0000 让用户以为免费
        assertTrue(notice.contains("约 $") || notice.contains("未配单价"), notice);
        assertFalse(notice.contains("\n"), "notice 是单行通道");
    }
}
