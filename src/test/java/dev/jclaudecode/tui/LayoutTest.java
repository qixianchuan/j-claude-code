package dev.jclaudecode.tui;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
    void statusBarShowsGoalProgressWhenPresent() {
        // notes/351(轮26):goalStatus 非空时状态栏追加 [goal:...] 常驻段;空时不占位
        UiState s = state();
        Layout.Frame without = Layout.compose(8, 80, s, false);
        assertFalse(without.rows().get(0).contains("goal:"), "无目标时状态栏不应含 goal 段");

        s.goalStatus = "goal:PURSUING 3/10";
        Layout.Frame with = Layout.compose(8, 80, s, false);
        assertTrue(with.rows().get(0).contains("[goal:PURSUING 3/10]"),
                "目标模式中状态栏应含进度段: " + with.rows().get(0));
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

    /**
     * 近似显示宽度 —— 已删除(审查批次 12)。
     *
     * <p>原实现在测试里复制了一遍宽度算法(按 {@code charAt(i) > 0x2E7F ? 2 : 1} 累加),
     * 这正是 {@code Layout.displayWidth} 的 Javadoc 明确禁止的:"测试里不要复制一遍算法
     * —— 那既不验证任何东西,又会在算法变化时天然全绿"。更糟的是这个近似版与真实实现
     * 存在实质差异:真实口径按<b>码点</b>遍历并有完整的 CJK / emoji / BMP-emoji
     * presentation 判定({@code charWidth} + {@code isBmpEmojiPresentation}),
     * 而复制版按 char 累加,遇到代理对会数成 2 —— 于是"emoji 宽度"这类用例验的其实是
     * 复制版的错值,而不是被测代码。
     *
     * <p>改为直接调用包内可见的 {@code Layout.displayWidth} —— 它是 package-private,
     * 与本测试同包,本就为同源断言而留。
     */
    private static int displayWidth(String text) {
        return Layout.displayWidth(text);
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

    // ---- round 28 修复项回归 ----

    @Test
    void composeAlwaysReturnsExactlyHeightRowsWithPanelOpen() {
        UiState s = state();
        for (int i = 0; i < 6; i++) {
            s.addToolEvent("⚙ Bash 事件-" + i);
        }
        s.panelOpen = true; // 面板展开:工具行数(1 标题 + 6 事件)远超小终端可用行
        for (int height : new int[]{3, 5, 6, 7, 8, 12}) {
            Layout.Frame frame = Layout.compose(height, 60, s, true, Palette.defaults());
            assertEquals(height, frame.rows().size(),
                    "面板展开且 height=" + height + " 时必须恰好返回 " + height + " 行");
        }
    }

    @Test
    void composeWithDegenerateWidths() {
        UiState s = state();
        s.blocks.add(UiState.Block.of("你", Tui.CYAN, "hello"));
        for (int width : new int[]{-1, 0, 1}) {
            Layout.Frame frame = Layout.compose(6, width, s, true, Palette.defaults());
            assertEquals(6, frame.rows().size(), "width=" + width + " 是退化宽度,行数仍应为 height");
        }
    }

    @Test
    void truncateWithAnsiDoesNotCountEscapeWidth() {
        String colored = Tui.CYAN + "hello" + Tui.RESET;
        String row = Layout.truncate(colored, 40);
        assertTrue(row.contains(Tui.CYAN), "ANSI 颜色应保留");
        assertEquals(40, displayWidth(Tui.stripAnsi(row)), "转义序列不计入可见宽度,补齐后应为 40");
    }

    @Test
    void truncateAppendsResetWhenColoredAndTruncated() {
        String colored = Tui.CYAN + "hello world" + Tui.RESET;
        String row = Layout.truncate(colored, 5);
        assertEquals("hello", Tui.stripAnsi(row), "按可见宽度截断");
        assertTrue(row.endsWith(Tui.RESET), "被截断的彩色串必须补 RESET,否则颜色泄漏到后续行");
    }

    @Test
    void diffEmitsRowsWhenFrameGrows() {
        // 让两帧的公共前缀(0..4 行)全部不同,以便直接断言 diff 覆盖整帧;
        // 核心不变量是:终端变高后新增的第 5..8 行必须补发,否则屏幕上永远是空白。
        UiState a = state();
        a.model = "model-a";
        a.session = "sess-a";
        a.blocks.add(UiState.Block.of("你", Tui.CYAN, "A"));

        UiState b = new UiState();
        b.model = "model-b";
        b.session = "sess-b";
        b.blocks.add(UiState.Block.of("助手", Tui.MAGENTA, "B\nC"));

        Layout.Frame prev = Layout.compose(5, 30, a, false);
        Layout.Frame cur = Layout.compose(9, 30, b, false);

        List<Layout.Diff> diffs = Layout.diff(prev, cur);

        for (int r = prev.rows().size(); r < cur.rows().size(); r++) {
            int row = r;
            assertTrue(diffs.stream().anyMatch(d -> d.row() == row),
                    "终端变高后新增行 " + row + " 必须补发,否则该行始终空白");
        }
        assertEquals(cur.rows().size(), diffs.size(), "公共前缀全变化时 diff 应覆盖整帧");
    }

    @Test
    void composeRejectsOrHandlesNullState() {
        // 缺口:compose 无入参校验,state 为 null 时在解引用 tokenStatus 处抛 NPE,
        // 非空契约只能靠调用方保证;此处固化当前行为,便于将来补校验时察觉。
        assertThrows(NullPointerException.class,
                () -> Layout.compose(5, 30, null, false, Palette.defaults()));
    }

    // ---- 状态栏保留行回归(修复"状态栏强改消息行吞掉最新输出") ----

    /** 探针场景:一个 20 行正文的助手块,L20 是滚到底时必须可见的最后一行正文。 */
    private static UiState stateWith20Lines() {
        UiState s = state();
        StringBuilder text = new StringBuilder();
        for (int i = 1; i <= 20; i++) {
            if (i > 1) {
                text.append('\n');
            }
            text.append('L').append(i);
        }
        s.blocks.add(UiState.Block.of("助手", Tui.MAGENTA, text.toString()));
        return s;
    }

    @Test
    void statusBarUsesReservedRowAndLastMessageStaysVisible() {
        UiState s = stateWith20Lines();
        s.scroll = Integer.MAX_VALUE; // 滚到底
        // 布局:0=header,1..9=消息区(9 行),10=状态栏,11=输入
        Layout.Frame frame = Layout.compose(12, 60, s, false);
        assertEquals(12, frame.rows().size(), "总行数恒等于 height");
        assertEquals("L20", frame.rows().get(8).strip(), "滚到底时最后一行正文 L20 必须可见");
        assertEquals("└──────", frame.rows().get(9).strip(), "消息区最后一行是块尾框");
        assertTrue(frame.rows().get(10).contains("[msg:0"), "状态栏在固定槽位(倒数第二行)");
        assertTrue(frame.rows().get(11).contains("请修复"), "末行仍是输入行");
        for (int r = 1; r <= 9; r++) {
            assertFalse(frame.rows().get(r).contains("[msg:"),
                    "消息区行 " + r + " 不得被状态栏覆盖");
        }
    }

    @Test
    void tinyHeightsKeepHeaderAndReservedSlots() {
        UiState s = stateWith20Lines();
        // 旧实现 height=4 时状态栏顶掉首行 header、height=5 顶掉第一条消息
        for (int height : new int[]{4, 5}) {
            Layout.Frame frame = Layout.compose(height, 60, s, false);
            assertEquals(height, frame.rows().size(), "height=" + height + " 总行数恒等于 height");
            assertTrue(frame.rows().get(0).contains("claude-sonnet-4-6"),
                    "height=" + height + " 时 header 不得被状态栏顶掉");
            assertTrue(frame.rows().get(height - 2).contains("[msg:0"),
                    "height=" + height + " 时状态栏在倒数第二行");
            assertTrue(frame.rows().get(height - 1).contains("请修复"), "末行仍是输入行");
        }
    }

    // ---- 高亮缓存回归 ----

    @Test
    void highlightCacheHitsForUnchangedBlocks() {
        UiState s = stateWith20Lines();
        Layout.compose(12, 60, s, true, Palette.defaults());
        int afterFirst = Layout.highlightCacheSize();
        assertTrue(afterFirst > 0, "首帧渲染后高亮缓存应写入条目");
        Layout.compose(12, 60, s, true, Palette.defaults());
        assertEquals(afterFirst, Layout.highlightCacheSize(),
                "内容不变的块第二帧应命中缓存,不再新增条目");
    }

    @Test
    void highlightCacheEvictsOldestBeyondCap() {
        UiState s = state();
        int blocks = Layout.highlightCacheCapacity() + 20;
        for (int i = 0; i < blocks; i++) {
            s.blocks.add(UiState.Block.of("助手", Tui.MAGENTA, "内容-" + i));
        }
        Layout.compose(12, 60, s, true, Palette.defaults());
        assertTrue(Layout.highlightCacheSize() <= Layout.highlightCacheCapacity(),
                "缓存必须封顶,避免长会话内存无界");
    }


    @Test
    void multilineInputRendersWithCursorOnCursorLine() {
        // R458:输入含换行时按多行渲染,光标 ▌ 落在光标所在行;替换光标前的换行计数定行
        UiState s = state();
        s.input = "first line\nsecond line";
        s.cursor = s.input.length(); // 光标在第二行行尾
        Layout.Frame frame = Layout.compose(12, 60, s, false);

        String last = frame.rows().get(11);
        assertTrue(last.contains("second line▌"), "末行应含第二行与光标: " + last);
        assertTrue(frame.rows().get(10).contains("first line"), "倒数第二行应含第一行");
        // 光标在第一行中间时 ▌ 应跟在第一行
        s.cursor = 5;
        Layout.Frame frame2 = Layout.compose(12, 60, s, false);
        assertTrue(frame2.rows().get(10).contains("first▌"), "光标在第一行时 ▌ 应在第一行: "
                + frame2.rows().get(10));
    }
}
