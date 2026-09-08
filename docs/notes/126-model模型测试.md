# 126 · /model 可用模型断言测试(round 150)

> 测试补充(2026-09-08)
> 目的:为 /model 无参输出中的"可用模型"列表(R86)补充断言覆盖。
> 输入:CliReplTest.runReplModelCommandPrintsCurrent(L170-188)审计。

---

## 1. 现状审计

| 维度 | 现状 |
|---|---|
| /model 无参输出(R86) | 含"可用模型: claude-sonnet-4-6 / gpt-4o-mini" |
| 现有测试 | 断言了"当前模型"和"tokens",未断言"可用模型" |
| 缺口 | R86 新增内容无测试保护 |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 追加断言 | runReplModelCommandPrintsCurrent 补 `contains("可用模型")` |
| D2 | 理由 | 防 R86 可用模型列表回归 |
