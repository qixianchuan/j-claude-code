package dev.jclaudecode.tool;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 输出截断服务测试(FR-16 / notes/06)。 */
class TruncateServiceTest {

    @Test
    void nullContentBecomesEmpty() {
        TruncateService.Result result = TruncateService.truncate(null, 100);
        assertEquals("", result.content());
        assertFalse(result.truncated());
    }

    /** 恰好等于上限时不算截断(边界不能 off-by-one)。 */
    @Test
    void exactLengthIsNotTruncated() {
        String content = "x".repeat(100);
        TruncateService.Result result = TruncateService.truncate(content, 100);
        assertFalse(result.truncated());
        assertEquals(100, result.content().length());
        assertEquals(content, result.content());
    }

    @Test
    void overLimitIsTruncatedAndMarked() {
        String content = "x".repeat(101);
        TruncateService.Result result = TruncateService.truncate(content, 100);
        assertTrue(result.truncated());
        assertTrue(result.content().contains("已截断"), "截断后必须有标注,模型才知道内容不完整");
        assertEquals("x".repeat(100) + "\n[内容过长,已截断]", result.content());
    }

    /**
     * 超大 maxChars 不得溢出:{@code String#substring} 只接受 int,
     * 未夹到 {@link Integer#MAX_VALUE} 时强转变负数会抛
     * {@link StringIndexOutOfBoundsException}(审查 round 28 修复)。
     */
    @Test
    void hugeMaxCharsDoesNotOverflow() {
        String content = "x".repeat(200);
        TruncateService.Result result = assertDoesNotThrow(
                () -> TruncateService.truncate(content, 3_000_000_000L));
        assertFalse(result.truncated());
        assertEquals(content, result.content());
    }
}
