# 125 · BashTool 超时 token 说明测试(round 149)

> 测试补充(2026-09-08)
> 目的:补 BashTool 超时输出中"与 token 预算无关"说明(notes/82)的断言覆盖。
> 输入:BashToolTimeoutWarningTest 审计。

---

## 1. 现状审计

| 测试 | 覆盖 |
|---|---|
| overMaxTimeoutShowsWarning | 断言含"截断到",未断言"token 预算" |
| withinMaxTimeoutNoWarning | 断言不含"截断到" |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 补充断言 | overMaxTimeoutShowsWarning 追加 `contains("token 预算")` |
| D2 | 理由 | 防 R82 的 token 预算说明回归丢失 |
