package dev.jclaudecode.tui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R532（第 5 批）：TUI /help 从单行 notice 改为消息区块。
 *
 * <p>旧实现手工维护 24 条命令，漏了 /sessions /cleanup /audit /mcp，且 520 显示列
 * 在 80 列终端被 Layout.truncate 静默截断。新实现直接由 SlashCommands.ALL 生成，
 * 本测试锁住“规格里的每个名字都出现”。
 */
class HelpTextTest {

    @Test
    void helpTextListsAllSpecCommands() {
        String help = Fullscreen.helpText();
        for (String name : dev.jclaudecode.cli.SlashCommands.names()) {
            assertTrue(help.contains(name), "帮助区块应含规格命令 " + name + ": " + help);
        }
        assertTrue(help.contains("README"), "应指引 README 命令表: " + help);
        assertTrue(help.contains("ESC"), "应提示 ESC 取消当前轮: " + help);
    }

    @Test
    void helpTextIsMultiline() {
        assertTrue(Fullscreen.helpText().contains("\n"),
                "/help 应使用多行区块，避免单行截断");
    }

    @Test
    void helpTextDoesNotLeakReplOnlyEntries() {
        String help = Fullscreen.helpText();
        assertFalse(help.contains("ToolSearch"), "TUI 索引不应含 REPL 专属 ToolSearch: " + help);
        assertTrue(help.contains("/init"), "命令面拉平后 TUI 应有 /init: " + help);
        assertTrue(help.contains("/usage") && help.contains("/mode") && help.contains("/history"),
                "命令面拉平后 TUI 应有 /usage /mode /history: " + help);
    }
}
