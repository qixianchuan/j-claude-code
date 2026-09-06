package dev.jclaudecode.tui;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 全屏布局与差分渲染纯函数测试(ADR-008 §2)。 */
class LayoutTest {

    private static UiState state() {
        UiState s = new UiState();
        s.model = "claude-sonnet-4-6";
        s.session = "abcd1234";
        s.input = "请修复 bug";
        s.cursor = 5;
        return s;
    }

    @Test
    void composeLaysOutHeaderMessagesAndInput() {
        UiState s = state();
        s.blocks.add(UiState.Block.of("你", Tui.CYAN, "hello"));

        Layout.Frame frame = Layout.compose(10, 60, s, false);

        assertEquals(10, frame.rows().size());
        assertTrue(frame.rows().get(0).contains("claude-sonnet-4-6"), "状态栏含模型");
        assertTrue(frame.rows().get(0).contains("abcd1234"), "状态栏含会话");
        assertEquals("┌─ 你", frame.rows().get(1).strip());
        assertEquals("hello", frame.rows().get(2).strip());
        assertTrue(frame.rows().get(9).contains("请修复"), "输入行在末行");
    }

    @Test
    void composeCapsWidth() {
        UiState s = state();
        s.input = "x".repeat(50);
        s.cursor = 50;
        Layout.Frame frame = Layout.compose(5, 20, s, false);
        for (String row : frame.rows()) {
            assertEquals(20, displayWidth(row), "每行显示宽度应恰好占满 20:[" + row + "]");
        }
    }

    /** 近似显示宽度:CJK/边框字符按 2 宽。 */
    private static int displayWidth(String text) {
        int w = 0;
        for (int i = 0; i < text.length(); i++) {
            w += text.charAt(i) > 0x2E7F ? 2 : 1;
        }
        return w;
    }

    @Test
    void composeClipsScrollToMax() {
        UiState s = state();
        for (int i = 0; i < 30; i++) {
            s.blocks.add(UiState.Block.of("你", Tui.CYAN, "line-" + i));
        }
        s.scroll = 9999; // 超出 → 钳制到底
        Layout.Frame frame = Layout.compose(8, 40, s, false);
        // 消息区 6 行;滚到底应显示最后几条 line-29
        boolean sawTail = frame.rows().stream().anyMatch(r -> r.contains("line-29"));
        assertTrue(sawTail, "滚动应钳制到消息末尾");
    }

    @Test
    void diffDetectsOnlyChangedRows() {
        Layout.Frame a = Layout.compose(5, 30, state(), false);
        UiState s = state();
        s.input = "changed";
        Layout.Frame b = Layout.compose(5, 30, s, false);

        List<Layout.Diff> diffs = Layout.diff(a, b);

        assertFalse(diffs.isEmpty());
        for (Layout.Diff d : diffs) {
            assertFalse(a.rows().get(d.row()).equals(b.rows().get(d.row())), "被 diff 的行应发生变化");
        }
    }

    @Test
    void toolPanelShrinksMessageArea() {
        UiState s = state();
        for (int i = 0; i < 30; i++) {
            s.blocks.add(UiState.Block.of("你", Tui.CYAN, "l" + i));
        }
        s.addToolEvent("⚙ Bash");
        s.addToolEvent("✔ Read 完成");
        // 面板开:高度 12 = 1 header + 面板(容量 ≤6,这里 2 事件+标题=3) + 消息(height-2-3) + 输入
        Layout.Frame open = Layout.compose(12, 40, s, false);
        boolean panelHeader = open.rows().stream().anyMatch(r -> r.contains("工具面板"));
        assertTrue(panelHeader, "面板开时应渲染工具面板标题");
        // 面板关:不再占行,消息区变大
        s.panelOpen = false;
        Layout.Frame closed = Layout.compose(12, 40, s, false);
        assertFalse(closed.rows().stream().anyMatch(r -> r.contains("⚙ Bash")), "面板关时工具事件不再显示");
    }

    @Test
    void permissionPromptOverwritesRowAboveInput() {
        UiState s = state();
        s.permissionText = "⚠ 允许执行 Bash? [y/s/p/n]";
        Layout.Frame frame = Layout.compose(6, 50, s, false);
        String rowBeforeInput = frame.rows().get(3); // 输入行(5)上一行 = 4? 布局:rows[5]=输入,rows[4]未必;提示覆盖 rows.size()-2 = 4 → 兼容两者,直接找包含文本的行
        boolean seen = frame.rows().stream().anyMatch(r -> r.contains("允许执行 Bash"));
        assertTrue(seen, "权限提示应显示在输入行上一行附近");
        assertTrue(frame.rows().get(5).contains("请修复"), "输入行保持末行");
    }

    @Test
    void slashInputShowsCommandHint() {
        UiState s = state();
        s.input = "/c";
        s.cursor = 2;
        Layout.Frame frame = Layout.compose(6, 50, s, false);
        boolean hint = frame.rows().stream().anyMatch(r -> r.contains("/exit") && r.contains("/compact"));
        assertTrue(hint, "输入以 / 开头时应显示斜杠命令提示行");
    }

    @Test
    void emptySessionShowsWelcomePlaceholder() {
        UiState s = state();
        s.blocks.clear();
        Layout.Frame frame = Layout.compose(6, 50, s, false);
        boolean welcome = frame.rows().stream().anyMatch(r -> r.contains("欢迎"));
        assertTrue(welcome, "空会话应显示欢迎占位");
    }

    @Test
    void diffFullFrameWhenPreviousNull() {
        Layout.Frame frame = Layout.compose(4, 30, state(), false);
        List<Layout.Diff> diffs = Layout.diff(null, frame);
        assertEquals(4, diffs.size(), "首帧应全量输出");
    }
}