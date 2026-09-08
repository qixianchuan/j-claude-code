# 141 · /model 切换后 token 百分比断言(round 174)

> 测试补充(2026-09-08)
> 目的:补 R169 盘点的 G7 缺口 —— /model 无参输出中 token 百分比格式断言。
> 输入:Cli.java L582-590(`TokenEstimator.statusText`)+TokenEstimator.java L150-155(`%.1f%% of %d`) 审计。

---

## 1. 现状审计

| 维度 | 现状 |
|---|---|
| 输出格式 | `[OK] ~123 tokens (0.1% of 200000)`(statusText) |
| 现有断言 | runReplModelCommandPrintsCurrent 只 `contains("tokens")` |
| 缺口 | G7:百分比格式 `%.1f%%` 未断言 |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 追加断言 | runReplModelCommandPrintsCurrent 补正则 `\\d+\\.\\d%`(如 0.1%) |
| D2 | 理由 | 防 statusText 百分比格式回归 |
