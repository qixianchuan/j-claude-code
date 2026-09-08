package dev.jclaudecode.tui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 状态行消息/压缩计数测试(notes/55):
 * UiState 字段赋值后 Layout 输出含 [msg:N compact:M]。
 *
 * <p>状态栏是<b>保留行</b>、位置固定在倒数第二行(height-2),因此这里用精确行号断言,
 * 而不是全帧扫描——全帧扫描发现不了"状态栏强改某个消息行"的吞行缺陷。
 */
class SessionStatsStatusLineTest {

    /** height=20 时状态栏固定槽位:倒数第二行(下标 18)。 */
    private static final int STATUS_BAR_ROW = 18;

    @Test
    void statusLineIncludesMessageAndCompactCounts() {
        UiState state = new UiState();
        state.model = "test-model";
        state.messageCount = 42;
        state.compactionCount = 3;
        state.toolDurationMs = 0;

        Layout.Frame frame = Layout.compose(20, 80, state, true);

        String statusRow = frame.rows().get(STATUS_BAR_ROW);
        assertTrue(statusRow.contains("[msg:42") && statusRow.contains("compact:3"),
                "状态栏(倒数第二行)应含 [msg:42 compact:3]: " + statusRow);
        // 状态栏之前的行(header + 消息区)不得出现状态内容——精确锁定"不吞消息行"
        for (int r = 0; r < STATUS_BAR_ROW; r++) {
            assertFalse(frame.rows().get(r).contains("[msg:42"),
                    "行 " + r + " 被状态栏覆盖,消息被吞");
        }
        assertTrue(frame.rows().get(19).contains("你>"), "末行仍是输入行");
    }

    @Test
    void zeroCountsStillDisplayed() {
        UiState state = new UiState();
        state.model = "m";
        state.messageCount = 0;
        state.compactionCount = 0;

        Layout.Frame frame = Layout.compose(20, 80, state, true);
        String statusRow = frame.rows().get(STATUS_BAR_ROW);
        assertTrue(statusRow.contains("[msg:0") && statusRow.contains("compact:0"),
                "msg:0 compact:0 仍应显示: " + statusRow);
    }

    @Test
    void toolDurationShownWhenPositive() {
        UiState state = new UiState();
        state.model = "m";
        state.toolDurationMs = 1234;

        Layout.Frame frame = Layout.compose(20, 80, state, true);
        assertTrue(frame.rows().get(STATUS_BAR_ROW).contains("[tool:1234ms]"),
                "工具耗时 >0 时状态栏应显示 [tool:Nms]");
    }
}
