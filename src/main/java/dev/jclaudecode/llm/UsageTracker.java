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
 */
public final class UsageTracker {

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
    private int measuredTurns;
    private int estimatedTurns;

    public UsageTracker() {
        this(System.getenv());
    }

    /** 测试接缝:注入环境变量表(生产路径读真实环境)。 */
    public UsageTracker(Map<String, String> env) {
        this.priceInputPerMTok = price(env, "JCC_PRICE_INPUT_PER_MTOK");
        this.priceOutputPerMTok = price(env, "JCC_PRICE_OUTPUT_PER_MTOK");
        this.budgetUsd = price(env, "JCC_MAX_BUDGET_USD");
    }

    /** 记一次供应商实测用量。 */
    public synchronized void addMeasured(Usage usage) {
        if (usage == null || !usage.isKnown()) {
            return;
        }
        measuredInput += usage.inputTokens();
        measuredOutput += usage.outputTokens();
        measuredTurns++;
    }

    /** 记一次估算用量(供应商未回 usage 时的兜底,保证预算仍然有数可依)。 */
    public synchronized void addEstimated(int inputTokens, int outputTokens) {
        if (inputTokens < 0 || outputTokens < 0) {
            return;
        }
        estimatedInput += inputTokens;
        estimatedOutput += outputTokens;
        estimatedTurns++;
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

    /** 估算成本(USD);未配置价格时返回 -1。 */
    public synchronized double costUsd() {
        if (!pricingConfigured()) {
            return -1;
        }
        return (totalInput() / 1_000_000.0) * priceInputPerMTok
                + (totalOutput() / 1_000_000.0) * priceOutputPerMTok;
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
