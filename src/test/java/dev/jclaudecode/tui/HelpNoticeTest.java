package dev.jclaudecode.tui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TUI /help 命令索引测试(notes/255 D2 / notes/256,round 319):
 * helpNotice 纯函数契约——单行、含全部 TUI 命令名、README 指引。
 */
class HelpNoticeTest {

    @Test
    void helpNoticeListsAllTuiCommands() {
        String help = Fullscreen.helpNotice();
        // 全部 TUI 可用命令(斜杠形态逐一出现;round 368 增 /clear;notes/348 增 /models /goal /rewind)
        for (String cmd : new String[]{"/quit", "/help", "/model", "/models", "/compact", "/clear", "/rewind", "/goal", "/theme", "/plan", "/status"}) {
            assertTrue(help.contains(cmd), "命令索引应含 " + cmd + ": " + help);
        }
        // 详情指引
        assertTrue(help.contains("README"), "应指引 README 命令表: " + help);
    }

    @Test
    void helpNoticeIsSingleLine() {
        // notice 是单行通道(Layout.compose 渲染为输入行替换)——绝不能引入换行
        String help = Fullscreen.helpNotice();
        assertFalse(help.contains("\n"), "helpNotice 必须是单行(notice 通道约束): " + help);
    }

    @Test
    void helpNoticeDoesNotLeakReplOnlyEntries() {
        // REPL 专属行不应出现:ToolSearch 在 TUI 无意义(工具经面板可见,notes/255 D2)
        String help = Fullscreen.helpNotice();
        assertFalse(help.contains("ToolSearch"), "TUI 索引不应含 REPL 专属 ToolSearch 行: " + help);
        // notes/380 G67 起口径变更:此前 TUI 刻意不做 /init,导致同一产品两个前端两套能力,
        // 用户切换前端后找不到命令。现改为命令面拉平(REPL/TUI 双向补齐),故 /init 应出现。
        assertTrue(help.contains("/init"), "命令面拉平后 TUI 应有 /init(notes/380): " + help);
        assertTrue(help.contains("/usage") && help.contains("/mode") && help.contains("/history"),
                "命令面拉平后 TUI 应有 /usage /mode /history: " + help);
    }

    @Test
    void modelsNoticeCompressesToSingleLine() {
        // notes/348(轮23):拉取结果压成单行清单;notice 是单行通道
        String one = Fullscreen.modelsNotice(java.util.List.of("m-a", "m-b"));
        assertFalse(one.contains("\n"), "modelsNotice 必须是单行: " + one);
        assertTrue(one.contains("m-a") && one.contains("m-b"), "应含全部模型 id: " + one);
        assertTrue(one.contains("2"), "应含数量: " + one);
        String empty = Fullscreen.modelsNotice(java.util.List.of());
        assertTrue(empty.contains("未返回"), "空列表应有明确提示: " + empty);
    }
}
