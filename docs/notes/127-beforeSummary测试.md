# 127 · /compact beforeSummary 测试(round 151)

> 测试补充(2026-09-08)
> 目的:为 /compact 前后摘要对比(R84)的 beforeSummary 字段补充断言覆盖。
> 输入:AgentLoopTest 审计——已有 beforeTokens/afterTokens/savedPct 断言,未覆盖 beforeSummary。

---

## 1. 现状审计

| 测试 | 覆盖 |
|---|---|
| fullCompactNow 调用 | assertNotNull(stats)+beforeTokens>0 |
| savedPct 防除零 | before=0 → 0% |
| beforeSummary(R84) | **缺口**——字段存在但未断言 |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 追加断言 | fullCompactNow 测试补 `assertNotNull(stats.beforeSummary())` |
| D2 | 理由 | 防 R84 beforeSummary 字段回归丢失 |
