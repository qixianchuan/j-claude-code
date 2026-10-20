package dev.jclaudecode.tui;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R530(复审 §5.3 第 2 步):TUI 渲染分支参数化矩阵。
 *
 * <p>此前 LayoutTest 以单场景断言为主,覆盖的是“某条分支对不对”;
 * 这里补的是“不同 (height, width, ansi, palette, 状态) 组合下,布局契约是否仍成立”。
 * 重点不是重复已有断言,而是把 Fullscreen 强依赖的两个不变量放到矩阵里:
 * <ul>
 *   <li>帧行数恒等于 {@code height};</li>
 *   <li>每行可见宽度恒等于 {@code width}(ANSI 不计宽);</li>
 * </ul>
 * 以及提示区/状态栏/工具面板这些容易在极端尺寸下互相挤占的分支。
 */
class LayoutMatrixTest {

    /** 状态变体:覆盖输入、通知、权限、斜杠提示、多行输入、工具面板、goal 段。 */
    private enum Mode {
        IDLE, BUSY, NOTICE, PERMISSION, SLASH, MULTILINE, PANEL, GOAL
    }

    private static UiState state(Mode mode) {
        UiState s = new UiState();
        s.model = "claude-sonnet-4-6";
        s.session = "abcd1234";
        s.input = "请修复 bug";
        s.cursor = s.input.length();
        s.blocks.add(UiState.Block.of("你", Tui.CYAN, "看看这个仓库"));
        s.blocks.add(UiState.Block.of("助手", Tui.MAGENTA, "好的\n正在检查"));
        switch (mode) {
            case BUSY -> s.busy = true;
            case NOTICE -> s.notice = "已完成: 2 个文件";
            case PERMISSION -> s.permissionText = "⚠ 允许执行 Bash? [y/n/s/p]";
            case SLASH -> {
                s.input = "/mod";
                s.cursor = s.input.length();
            }
            case MULTILINE -> {
                s.input = "line1\nline2\nline3";
                s.cursor = s.input.length();
            }
            case PANEL -> {
                s.panelOpen = true;
                for (int i = 0; i < 8; i++) {
                    s.addToolEvent("⚙ Bash 事件-" + i);
                }
            }
            case GOAL -> s.goalStatus = "goal:PURSUING 3/10";
            default -> {
                // IDLE:基础状态
            }
        }
        return s;
    }

    /** 8 状态 × 5 高度 × 4 宽度 × 2 ANSI × 2 主题 = 640 组。 */
    private static Stream<Arguments> matrix() {
        List<Arguments> out = new ArrayList<>();
        for (Mode mode : Mode.values()) {
            for (int height : new int[]{3, 5, 8, 12, 24}) {
                for (int width : new int[]{1, 10, 40, 80}) {
                    for (boolean ansi : new boolean[]{false, true}) {
                        for (Palette palette : List.of(Palette.defaults(), Palette.plain())) {
                            out.add(Arguments.of(mode, height, width, ansi, palette));
                        }
                    }
                }
            }
        }
        return out.stream();
    }

    @ParameterizedTest(name = "{0} h={1} w={2} ansi={3}")
    @MethodSource("matrix")
    void frameIsAlwaysExactlyHeightRowsAndWidthColumns(
            Mode mode, int height, int width, boolean ansi, Palette palette) {
        Layout.Frame frame = Layout.compose(height, width, state(mode), ansi, palette);

        assertEquals(height, frame.rows().size(),
                "帧行数必须恒等于 height:" + mode + " h=" + height + " w=" + width);
        for (int r = 0; r < frame.rows().size(); r++) {
            String row = frame.rows().get(r);
            assertEquals(width, Layout.displayWidth(row),
                    "第 " + r + " 行可见宽度必须等于 width:" + mode
                            + " h=" + height + " w=" + width + " [" + row + "]");
        }
    }

    @ParameterizedTest(name = "{0} h={1} w={2}")
    @MethodSource("matrix")
    void palettesChangeOnlyColorsNotLayout(
            Mode mode, int height, int width, boolean ansi, Palette palette) {
        // 同一状态在两套主题下渲染:可见文本(剥掉 ANSI)必须逐行一致。
        // 主题只应影响颜色,不应改变换行、截断或提示区归属。
        Layout.Frame themed = Layout.compose(height, width, state(mode), true, Palette.defaults());
        Layout.Frame plain = Layout.compose(height, width, state(mode), true, Palette.plain());

        assertEquals(themed.rows().size(), plain.rows().size(), "主题不应改变行数");
        for (int r = 0; r < themed.rows().size(); r++) {
            assertEquals(Tui.stripAnsi(themed.rows().get(r)), Tui.stripAnsi(plain.rows().get(r)),
                    "主题只应改颜色,不应改第 " + r + " 行内容:" + mode
                            + " h=" + height + " w=" + width);
        }
    }

    @Test
    void statusBarKeepsReservedRowWhenHeightAllows() {
        // height>=3 时状态栏固定在倒数第二行,末行永远是输入行。
        for (int height : new int[]{3, 4, 5, 8, 12}) {
            Layout.Frame frame = Layout.compose(height, 80, state(Mode.IDLE), false, Palette.defaults());
            assertTrue(frame.rows().get(height - 2).contains("[msg:"),
                    "height=" + height + " 时状态栏应占倒数第二行");
            assertTrue(frame.rows().get(height - 1).contains("请修复"),
                    "height=" + height + " 时末行应是输入行");
        }
    }

    @Test
    void permissionHintTakesPrecedenceOverSlashHint() {
        UiState s = state(Mode.SLASH);
        s.permissionText = "⚠ 允许执行 Bash? [y/n]";

        Layout.Frame frame = Layout.compose(8, 80, s, false, Palette.defaults());

        assertTrue(frame.rows().get(6).contains("允许执行 Bash"),
                "权限提示应占据输入区上一行: " + frame.rows().get(6));
        assertFalse(String.join("\n", frame.rows()).contains("斜杠命令:"),
                "权限提示优先,不应同时出现斜杠命令提示");
        assertTrue(frame.rows().get(7).contains("/mod"), "输入行仍保持在末行");
    }

    @Test
    void slashHintAppearsForPartialCommand() {
        Layout.Frame frame = Layout.compose(8, 80, state(Mode.SLASH), false, Palette.defaults());

        assertTrue(frame.rows().get(6).contains("斜杠命令:"),
                "输入以 / 开头时应显示命令提示: " + frame.rows().get(6));
        assertFalse(frame.rows().get(6).contains("允许执行"), "无权限请求时不应出现权限提示");
    }

    @Test
    void noticeReplacesInputAndHidesCursor() {
        UiState s = state(Mode.MULTILINE);
        s.notice = "已完成";

        Layout.Frame frame = Layout.compose(10, 80, s, false, Palette.defaults());

        String last = frame.rows().get(9);
        assertTrue(last.contains("已完成"), "notice 应占据输入行: " + last);
        assertFalse(last.contains("▌"), "notice 显示时不应再画输入光标");
        assertFalse(String.join("\n", frame.rows()).contains("line1"),
                "notice 显示时不应同时渲染原输入文本");
    }

    @Test
    void toolPanelRowsNeverExceedCapOrHeight() {
        UiState s = state(Mode.PANEL);
        for (int height : new int[]{3, 4, 5, 6, 8, 12, 24}) {
            Layout.Frame frame = Layout.compose(height, 80, s, false, Palette.defaults());
            long panelRows = frame.rows().stream()
                    .filter(r -> r.contains("工具面板") || r.startsWith("  ⚙"))
                    .count();
            int expectedMax = Math.min(6, Math.max(0, height - 2));

            assertEquals(height, frame.rows().size(), "height=" + height + " 行数不变量");
            assertTrue(panelRows <= expectedMax,
                    "height=" + height + " 时面板行数应 <= " + expectedMax + ",实际 " + panelRows);
            assertTrue(frame.rows().get(0).contains("claude-sonnet-4-6"),
                    "面板展开也不得挤掉 header");
        }
    }

    @Test
    void scrollSentinelShowsLatestBlockAtEveryHeight() {
        for (int height : new int[]{5, 8, 12, 24}) {
            UiState s = state(Mode.IDLE);
            s.blocks.clear();
            for (int i = 0; i < 30; i++) {
                s.blocks.add(UiState.Block.of("你", Tui.CYAN, "line-" + i));
            }
            s.scroll = Integer.MAX_VALUE;

            Layout.Frame frame = Layout.compose(height, 80, s, false, Palette.defaults());

            assertTrue(frame.rows().stream().anyMatch(r -> r.contains("line-29")),
                    "height=" + height + " 滚到底时应能看到最后一条正文");
        }
    }
}
