# 109 · /model token 百分比测试(round 123)

> 测试补充(2026-09-08)
> 目的:为 /model 无参输出 token 用量(R115 特性)补充断言覆盖。
> 输入:CliReplTest.runReplModelCommandPrintsCurrent(L170-187)审计。

---

## 1. 现状审计

| 维度 | 现状 |
|---|---|
| /model 无参(R115) | handleModelInput 打印模型信息 + runRepl else 分支补 statusText |
| 现有测试 | runReplModelCommandPrintsCurrent 断言 "当前模型: Test",未断言 token 用量 |
| 缺口 | statusText 输出(R115 新增)无测试保护 |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 追加断言 | runReplModelCommandPrintsCurrent 补 `contains("tokens")`(statusText 输出格式) |
| D2 | 理由 | 防 R115 else 分支回归 |
