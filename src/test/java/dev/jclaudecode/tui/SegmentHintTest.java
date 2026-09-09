package dev.jclaudecode.tui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TUI 会话分段提示测试(notes/263 G49 / notes/264,round 327):
 * segmentHint 纯函数契约——与 REPL(Cli L558-562,JCC_SESSION_MAX_LINES)同口径。
 */
class SegmentHintTest {

    @Test
    void belowThresholdReturnsNull() {
        assertNull(Fullscreen.segmentHint(500, 500), "等于阈值不提示(严格大于才提示,与 REPL 一致)");
        assertNull(Fullscreen.segmentHint(100, 500), "未超限不提示");
    }

    @Test
    void aboveThresholdReturnsHintWithCounts() {
        String hint = Fullscreen.segmentHint(501, 500);
        assertTrue(hint.contains("501"), "应含当前记录数: " + hint);
        assertTrue(hint.contains("500"), "应含阈值: " + hint);
        assertTrue(hint.contains("/compact"), "应建议 /compact: " + hint);
    }

    @Test
    void disabledWhenMaxLinesNonPositive() {
        // maxLines<=0 禁用(与 REPL L561 `if (maxLines > 0 && ...)` 同语义)
        assertNull(Fullscreen.segmentHint(999_999, 0), "maxLines=0 应禁用提示");
        assertNull(Fullscreen.segmentHint(999_999, -1), "maxLines<0 应禁用提示");
    }

    @Test
    void hintIsSingleLine() {
        // notice 是单行通道(Layout 输入行替换,notes/255 D2)——绝不能引入换行
        String hint = Fullscreen.segmentHint(501, 500);
        assertFalse(hint.contains("\n"), "segmentHint 必须是单行(notice 通道约束): " + hint);
        assertEquals(hint.strip(), hint, "不应带首尾空白");
    }
}
