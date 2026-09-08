package dev.jclaudecode.tui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 状态行消息/压缩计数测试(notes/55):
 * UiState 字段赋值后 Layout 输出含 [msg:N compact:M]。
 */
class SessionStatsStatusLineTest {

    @Test
    void statusLineIncludesMessageAndCompactCounts() {
        UiState state = new UiState();
        state.model = "test-model";
        state.messageCount = 42;
        state.compactionCount = 3;
        state.toolDurationMs = 0;

        Layout.Frame frame = Layout.compose(20, 80, state, true);

        // 找到含状态信息的行
        boolean found = false;
        for (String row : frame.rows()) {
            if (row.contains("[msg:42") && row.contains("compact:3")) {
                found = true;
                break;
            }
        }
        assertTrue(found, "状态行应含 [msg:42 compact:3]: " + String.join(" | ", frame.rows()));
    }

    @Test
    void zeroCountsStillDisplayed() {
        UiState state = new UiState();
        state.model = "m";
        state.messageCount = 0;
        state.compactionCount = 0;

        Layout.Frame frame = Layout.compose(20, 80, state, true);
        boolean found = false;
        for (String row : frame.rows()) {
            if (row.contains("[msg:0") && row.contains("compact:0")) {
                found = true;
                break;
            }
        }
        assertTrue(found, "msg:0 compact:0 仍应显示");
    }
}
