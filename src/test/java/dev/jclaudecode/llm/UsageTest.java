package dev.jclaudecode.llm;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Usage 的缓存字段(notes/364,阶段十 G53):
 * 两参兼容构造器、hasCacheInfo、plus 的逐项求和与未知传播。
 */
class UsageTest {

    @Test
    void twoArgConstructorKeepsCacheUnknown() {
        Usage u = new Usage(10, 5);
        assertTrue(u.isKnown());
        assertFalse(u.hasCacheInfo(), "兼容构造器的缓存字段应为未知");
        assertEquals(-1, u.cacheReadTokens());
        assertEquals(-1, u.cacheCreationTokens());
    }

    @Test
    void unknownConstantHasNoCacheInfo() {
        assertFalse(Usage.UNKNOWN.hasCacheInfo());
        assertFalse(Usage.UNKNOWN.isKnown());
    }

    @Test
    void plusSumsCacheFieldsWhenBothKnown() {
        Usage a = new Usage(100, 50, 1000, 200);
        Usage b = new Usage(100, 50, 1500, 300);
        Usage sum = a.plus(b);
        assertEquals(200, sum.inputTokens());
        assertEquals(100, sum.outputTokens());
        assertEquals(2500, sum.cacheReadTokens());
        assertEquals(500, sum.cacheCreationTokens());
    }

    @Test
    void plusPropagatesUnknownCachePerField() {
        // 一侧有缓存信息、一侧没有(如 OpenAI 与 Anthropic 混用——同一进程不会发生,但语义要稳)
        Usage a = new Usage(100, 50, 1000, 200);
        Usage b = new Usage(100, 50);
        Usage sum = a.plus(b);
        assertEquals(-1, sum.cacheReadTokens(), "任一侧未知则该字段整体未知");
        assertEquals(-1, sum.cacheCreationTokens());
    }

    @Test
    void plusWithUnknownSideIsFullyUnknown() {
        Usage sum = new Usage(1, 2, 3, 4).plus(Usage.UNKNOWN);
        assertFalse(sum.isKnown());
        assertFalse(sum.hasCacheInfo());
    }

    @Test
    void totalExcludesCacheTokens() {
        // 缓存 token 与 input 互不包含(notes/364 §1.3),total 是"输入+输出",
        // 不能把缓存重复计入
        Usage u = new Usage(100, 50, 9000, 500);
        assertEquals(150, u.total());
    }
}
