package dev.jclaudecode.llm;

import java.util.Locale;
import java.util.Map;

/**
 * 会话级用量与成本累计(notes/337,学自 soloncode-ref 的 {@code RunEndEvent.metrics} 与
 * {@code PrintMode.estimateCostUsd};预算熔断对应其 {@code --max-budget-usd} / 退出码 4)。
 *
 * <p><b>两个数字来源,必须分开记</b>:供应商回了 usage 就是"实测",没回就用
 * {@link dev.jclaudecode.loop.TokenEstimator} 估一个——两者混在一起会让"这钱到底花在哪"
 * 说不清。本类分别累计,汇总文案里也分开显示。</p>
 *
 * <p><b>为什么估价不硬编码价目表</b>:各家价格随时变,写死在代码里必然过期且误导。
 * 改由 {@code JCC_PRICE_INPUT_PER_MTOK} / {@code JCC_PRICE_OUTPUT_PER_MTOK}
 * (每百万 token 的美元价)配置;未配置则只报 token 数、不报金额,并且**不做预算判定**
 * (没有价格就算不出钱,宁可如实说"无法判定"也不要假装放行)。</p>
 *
 * <p><b>环境变量</b>:
 * <ul>
 *   <li>{@code JCC_PRICE_INPUT_PER_MTOK} / {@code JCC_PRICE_OUTPUT_PER_MTOK} —— 单价(美元/百万 token)</li>
 *   <li>{@code JCC_MAX_BUDGET_USD} —— 本会话成本上限,超限即停;未配置则不限制</li>
 * </ul>
 *
 * <p><b>缓存计费(notes/364,阶段十 G53)</b>:Anthropic 的缓存 token 与输入 token
 * 互不包含,且计费分档——命中 0.1×、写入 1.25× 输入价。这两个<b>乘数</b>是官方公布的
 * 稳定比率(区别于会过期的价目表),以常量写死;单价本身仍走可配置的
 * {@code JCC_PRICE_INPUT_PER_MTOK}。OpenAI 不回缓存字段,该项自然为 0。</p>
 */
public final class UsageTracker {

    /** 缓存命中的计费乘数(Anthropic 官方:0.1× 输入价)。 */
    public static final double CACHE_READ_MULTIPLIER = 0.1;
    /** 缓存写入的计费乘数(Anthropic 官方:1.25× 输入价)。 */
    public static final double CACHE_CREATION_MULTIPLIER = 1.25;

    /** 进程共享实例:/model 切换会重建 loop,累计不能跟着归零。 */
    private static final UsageTracker SHARED = new UsageTracker();

    /** 进程共享的会话级累计器。 */
    public static UsageTracker shared() {
        return SHARED;
    }

    private final double priceInputPerMTok;
    private final double priceOutputPerMTok;
    private final double budgetUsd;

    private long measuredInput;
    private long measuredOutput;
    private long estimatedInput;
    private long estimatedOutput;
    private long measuredCacheRead;
    private long measuredCacheCreation;
    private int measuredTurns;
    private int estimatedTurns;

    /** R506:单轮用量快照(趋势展示用;measured=false 表示供应商未回 usage 的估算轮)。 */
    public record TurnUsage(boolean measured, long inputTokens, long outputTokens) {
    }

    /** R506:最近轮次快照上限(旧→新,超出淘汰最旧;常驻内存最多 20 条小记录)。 */
    static final int RECENT_LIMIT = 20;
    private final java.util.ArrayDeque<TurnUsage> recentTurns = new java.util.ArrayDeque<>();

    /** 调用方已持锁(两个 add 方法均为 synchronized)。 */
    private void remember(TurnUsage usage) {
        if (recentTurns.size() >= RECENT_LIMIT) {
            recentTurns.pollFirst();
        }
        recentTurns.addLast(usage);
    }

    public UsageTracker() {
        this(System.getenv());
    }

    /** 测试接缝:注入环境变量表(生产路径读真实环境)。 */
    public UsageTracker(Map<String, String> env) {
        this.priceInputPerMTok = price(env, "JCC_PRICE_INPUT_PER_MTOK");
        this.priceOutputPerMTok = price(env, "JCC_PRICE_OUTPUT_PER_MTOK");
        this.budgetUsd = price(env, "JCC_MAX_BUDGET_USD");
    }

    /** 记一次供应商实测用量(含缓存 token,若供应商回报)。 */
    public synchronized void addMeasured(Usage usage) {
        if (usage == null || !usage.isKnown()) {
            return;
        }
        measuredInput += usage.inputTokens();
        measuredOutput += usage.outputTokens();
        if (usage.cacheReadTokens() >= 0) {
            measuredCacheRead += usage.cacheReadTokens();
        }
        if (usage.cacheCreationTokens() >= 0) {
            measuredCacheCreation += usage.cacheCreationTokens();
        }
        measuredTurns++;
        remember(new TurnUsage(true, usage.inputTokens(), usage.outputTokens()));
    }

    /** 记一次估算用量(供应商未回 usage 时的兜底,保证预算仍然有数可依)。 */
    public synchronized void addEstimated(int inputTokens, int outputTokens) {
        if (inputTokens < 0 || outputTokens < 0) {
            return;
        }
        estimatedInput += inputTokens;
        estimatedOutput += outputTokens;
        estimatedTurns++;
        remember(new TurnUsage(false, inputTokens, outputTokens));
    }

    public synchronized long totalInput() {
        return measuredInput + estimatedInput;
    }

    public synchronized long totalOutput() {
        return measuredOutput + estimatedOutput;
    }

    public synchronized int turns() {
        return measuredTurns + estimatedTurns;
    }

    public synchronized int measuredTurns() {
        return measuredTurns;
    }

    public synchronized int estimatedTurns() {
        return estimatedTurns;
    }

    /** 累计缓存命中 token(0.1× 计费);供应商未回缓存字段时为 0。 */
    public synchronized long cacheRead() {
        return measuredCacheRead;
    }

    /** 累计缓存写入 token(1.25× 计费);供应商未回缓存字段时为 0。 */
    public synchronized long cacheCreation() {
        return measuredCacheCreation;
    }

    /** 价格是否已配置(两档都配才算)。未配置时金额与预算判定都不可用。 */
    public boolean pricingConfigured() {
        return priceInputPerMTok >= 0 && priceOutputPerMTok >= 0;
    }

    /** 是否配置了预算上限。 */
    public boolean budgetConfigured() {
        return budgetUsd > 0;
    }

    public double budgetUsd() {
        return budgetUsd;
    }

    /** 估算成本(USD);未配置价格时返回 -1。缓存命中/写入按官方乘数分档计(notes/364)。 */
    public synchronized double costUsd() {
        if (!pricingConfigured()) {
            return -1;
        }
        double base = (totalInput() / 1_000_000.0) * priceInputPerMTok
                + (totalOutput() / 1_000_000.0) * priceOutputPerMTok;
        double cache = (measuredCacheRead / 1_000_000.0) * priceInputPerMTok * CACHE_READ_MULTIPLIER
                + (measuredCacheCreation / 1_000_000.0) * priceInputPerMTok * CACHE_CREATION_MULTIPLIER;
        return base + cache;
    }

    /**
     * 是否已超预算。未配置预算或未配置价格时恒为 false(无法判定就不拦)。
     */
    public synchronized boolean overBudget() {
        if (!budgetConfigured() || !pricingConfigured()) {
            return false;
        }
        return costUsd() >= budgetUsd;
    }

    /**
     * 汇总文案,供 {@code /usage} 与状态行使用。
     *
     * @return 多行文本(不含前导换行)
     */
    public synchronized String summary() {
        StringBuilder sb = new StringBuilder();
        sb.append("用量: 输入 ").append(totalInput()).append(" tok / 输出 ").append(totalOutput())
                .append(" tok(模型调用 ").append(turns()).append(" 次");
        if (estimatedTurns > 0) {
            sb.append(";其中 ").append(estimatedTurns).append(" 次为估算(供应商未回 usage)");
        }
        sb.append(')');
        sb.append('\n');
        if (measuredCacheRead > 0 || measuredCacheCreation > 0) {
            sb.append("缓存: 命中 ").append(measuredCacheRead).append(" tok(0.1×)/ 写入 ")
                    .append(measuredCacheCreation).append(" tok(1.25×)")
                    .append(" — 开启方式 JCC_PROMPT_CACHE=1");
            sb.append('\n');
        }
        if (pricingConfigured()) {
            sb.append("成本: 约 $").append(String.format(Locale.ROOT, "%.4f", costUsd()));
            if (budgetConfigured()) {
                sb.append(" / 上限 $").append(String.format(Locale.ROOT, "%.2f", budgetUsd));
            }
            sb.append("(按 JCC_PRICE_*_PER_MTOK 计算)");
        } else {
            sb.append("成本: 未配置单价,无法估算(设置 JCC_PRICE_INPUT_PER_MTOK / "
                    + "JCC_PRICE_OUTPUT_PER_MTOK 后可用)");
        }
        if (budgetConfigured() && !pricingConfigured()) {
            sb.append('\n').append("提示: 已设 JCC_MAX_BUDGET_USD,但缺少单价配置,预算熔断不会生效");
        }
        // R506:近几轮输出 token 趋势(≥3 轮才展示,免噪音);估算轮带 (e) 标注
        if (recentTurns.size() >= 3) {
            int from = Math.max(0, recentTurns.size() - 10);
            StringBuilder trend = new StringBuilder("近 ").append(recentTurns.size() - from)
                    .append(" 轮输出 tok: ");
            int idx = 0;
            for (TurnUsage t : recentTurns) {
                if (idx >= from) {
                    trend.append(idx > from ? " · " : "").append(t.outputTokens());
                    if (!t.measured()) {
                        trend.append("(e)");
                    }
                }
                idx++;
            }
            sb.append('\n').append(trend);
        }
        return sb.toString();
    }

    /** 读非负 double 配置;未配置或非法返回 -1。 */
    private static double price(Map<String, String> env, String key) {
        String raw = env.get(key);
        if (raw == null || raw.isBlank()) {
            return -1;
        }
        try {
            double v = Double.parseDouble(raw.strip());
            return v < 0 ? -1 : v;
        } catch (NumberFormatException e) {
            System.err.println("[警告] 环境变量 " + key + " 不是合法数字,已忽略: " + raw);
            return -1;
        }
    }
}
