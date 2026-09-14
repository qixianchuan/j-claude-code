package dev.jclaudecode.llm;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 用量与成本累计 + 预算熔断(notes/337):实测/估算分列,缺价格则如实说"算不出来"。 */
class UsageTrackerTest {

    private static UsageTracker tracker(String... kv) {
        Map<String, String> env = new java.util.LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            env.put(kv[i], kv[i + 1]);
        }
        return new UsageTracker(env);
    }

    @Test
    void withoutPricesCostIsUnknownAndBudgetNeverBlocks() {
        UsageTracker t = tracker("JCC_MAX_BUDGET_USD", "1");
        t.addMeasured(new Usage(1000, 500));

        assertEquals(1500, t.totalInput() + t.totalOutput());
        assertEquals(-1, t.costUsd(), "未配单价就不能凭空算钱");
        assertFalse(t.overBudget(), "算不出成本就不该拦(也不该假装放行:summary 会提示)");
        assertTrue(t.summary().contains("未配置单价"));
        assertTrue(t.summary().contains("预算熔断不会生效"), "要明确告警而不是静默");
    }

    /** R506:近轮输出趋势 —— ≥3 轮才展示,估算轮带 (e) 标注,窗口上限 10 轮。 */
    @Test
    void summaryShowsRecentTurnTrend() {
        UsageTracker t = tracker();
        t.addMeasured(new Usage(100, 10));
        t.addEstimated(200, 20);
        assertFalse(t.summary().contains("轮输出 tok"), "不足 3 轮不出趋势行,免噪音");

        t.addEstimated(300, 30);
        t.addEstimated(400, 40);
        String summary = t.summary();
        assertTrue(summary.contains("近 4 轮输出 tok"), summary);
        assertTrue(summary.contains("10 · 20(e) · 30(e) · 40(e)"), summary);
        // 估算轮数口径不变
        assertEquals(3, t.estimatedTurns());
    }

    @Test
    void computesCostFromConfiguredPrices() {
        // $3 / 百万输入,$15 / 百万输出(典型档)
        UsageTracker t = tracker("JCC_PRICE_INPUT_PER_MTOK", "3", "JCC_PRICE_OUTPUT_PER_MTOK", "15");
        t.addMeasured(new Usage(1_000_000, 100_000));

        assertEquals(3.0 + 1.5, t.costUsd(), 1e-9);
        assertTrue(t.summary().contains("成本"));
    }

    @Test
    void budgetTripsOnlyWhenPriced() {
        UsageTracker t = tracker("JCC_PRICE_INPUT_PER_MTOK", "3",
                "JCC_PRICE_OUTPUT_PER_MTOK", "15", "JCC_MAX_BUDGET_USD", "1");
        assertFalse(t.overBudget());

        t.addMeasured(new Usage(1_000_000, 0));   // $3 > $1
        assertTrue(t.overBudget());
        assertTrue(t.summary().contains("上限"));
    }

    @Test
    void measuredAndEstimatedAreTrackedSeparately() {
        UsageTracker t = tracker();
        t.addMeasured(new Usage(10, 20));
        t.addEstimated(30, 40);

        assertEquals(40, t.totalInput());
        assertEquals(60, t.totalOutput());
        assertEquals(2, t.turns());
        assertEquals(1, t.measuredTurns());
        assertEquals(1, t.estimatedTurns());
        assertTrue(t.summary().contains("估算"), "估算次数必须外显,否则看不出数字可信度");
    }

    @Test
    void unknownUsageIsIgnoredInMeasuredPath() {
        UsageTracker t = tracker();
        t.addMeasured(Usage.UNKNOWN);
        t.addMeasured(null);
        assertEquals(0, t.turns(), "未知用量不算一次实测,避免用 0 冒充'没消耗'");
    }

    @Test
    void invalidPriceFallsBackToUnknown() {
        UsageTracker t = tracker("JCC_PRICE_INPUT_PER_MTOK", "abc", "JCC_PRICE_OUTPUT_PER_MTOK", "15");
        assertFalse(t.pricingConfigured(), "非法值应被忽略而不是当成 0 价");
        assertEquals(-1, t.costUsd());
    }

    @Test
    void usageArithmeticTreatsPartialAsUnknown() {
        assertEquals(30, new Usage(10, 20).total());
        assertEquals(-1, Usage.UNKNOWN.total());
        assertEquals(Usage.UNKNOWN, new Usage(10, 20).plus(Usage.UNKNOWN),
                "缺一侧就不能把总账算成偏低的数字");
        assertEquals(new Usage(11, 22), new Usage(10, 20).plus(new Usage(1, 2)));
    }

    @Test
    void cacheTokensAreAccumulatedAndShown() {
        UsageTracker t = tracker();
        t.addMeasured(new Usage(100, 50, 2_000_000, 1_000_000));
        assertEquals(2_000_000, t.cacheRead());
        assertEquals(1_000_000, t.cacheCreation());
        assertTrue(t.summary().contains("缓存"), "缓存命中必须外显");
        assertTrue(t.summary().contains("0.1×"));
        assertTrue(t.summary().contains("1.25×"));
    }

    @Test
    void cacheCostUsesOfficialMultipliers() {
        // $3 / 百万输入:命中 1M = $0.3(0.1×),写入 1M = $3.75(1.25×)
        UsageTracker t = tracker("JCC_PRICE_INPUT_PER_MTOK", "3", "JCC_PRICE_OUTPUT_PER_MTOK", "15");
        t.addMeasured(new Usage(0, 0, 1_000_000, 1_000_000));
        assertEquals(0.3 + 3.75, t.costUsd(), 1e-9,
                "缓存计费必须按官方乘数分档,不能混进全价输入");
    }

    @Test
    void openAiStyleUsageWithoutCacheFieldsKeepsCostUnchanged() {
        UsageTracker t = tracker("JCC_PRICE_INPUT_PER_MTOK", "3", "JCC_PRICE_OUTPUT_PER_MTOK", "15");
        t.addMeasured(new Usage(1_000_000, 100_000));
        double without = t.costUsd();
        t.addMeasured(new Usage(1_000_000, 100_000)); // 两参数构造器:缓存未知
        assertEquals(2 * without, t.costUsd(), 1e-9, "未知缓存不得按 0 参与求和后改变已有口径");
    }
}
