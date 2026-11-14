package dev.jclaudecode.tool;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 挂账 6.4:装配期预算必须有一个 stdout 下界。
 *
 * <p>缺陷不是"现在会算错",而是"预算没有下界":{@code budget = DEFAULT_MAX_CHARS
 * - content.length() - footer.length()} 一旦因常量被调小而变负,下游三处
 * {@code Math.max(budget, 0)} 会把两层截断一起归零,输出全丢只剩 footer。单测把
 * "总上限被调小"这一将来条件直接注入到包级 {@link BashTool#outputBudget} 上验证。
 */
class BashToolBudgetTest {

    /**
     * 关键回归:即使总上限小到连 content + footer 都装不下,也必须至少留 N 字符 stdout。
     * 修复前 {@code outputBudget(50, 40, 40)} 返回 -30(随后被夹成 0),本例变红。
     */
    @Test
    void budgetKeepsMinimumStdoutWhenMaxCharsIsTiny() {
        int budget = BashTool.outputBudget(50, 40, 40);

        assertTrue(budget >= BashTool.MIN_OUTPUT_BUDGET,
                "总上限被调小时预算也不得归零,否则 stdout/stderr 被两层截断全砍、只剩 footer;实际 budget="
                        + budget);
    }

    /** 常态口径不能变:上限充足时预算仍等于"上限 - content - footer"。 */
    @Test
    void budgetUnchangedForNormalMaxChars() {
        long max = TruncateService.DEFAULT_MAX_CHARS;
        assertEquals((int) max - 60 - 200, BashTool.outputBudget(max, 60, 200),
                "常态(30k 上限)下加下界不得改变原有预算分配");
    }
}
