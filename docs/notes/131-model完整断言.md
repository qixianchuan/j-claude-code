# 131 · /model 无参完整断言审计(round 155)

> 测试审计(2026-09-08)
> 目的:确认 /model 无参输出所有关键内容均有断言。
> 输入:CliReplTest.runReplModelCommandPrintsCurrent(L170-188)审计。

---

## 1. 现状审计

| 断言 | 覆盖 |
|---|---|
| `contains("当前模型: Test")` | 模型展示名 ✅ |
| `contains("tokens")` | token 用量(notes/109) ✅ |
| `contains("可用模型")` | 可用模型列表(notes/126) ✅ |
| `contains("用法:")` | 用法提示 |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 追加断言 | runReplModelCommandPrintsCurrent 补 `contains("用法:")` |
| D2 | 理由 | 防 R73 handleModelInput 用法提示回归 |
