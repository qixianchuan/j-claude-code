# 137 · /init 模板内容测试(round 170)

> 测试补充(2026-09-08)
> 目的:补 R169 盘点的 G1/G2 缺口 —— /init 模板 deny 正则示例 + systemAppend 示例断言。
> 输入:InitCommandTest.createsSettingsAndMcpFiles(L38-48)+Cli.handleInitCommand() 模板。

---

## 1. 现状审计

| 缺口 | 现状 |
|---|---|
| G1 | createsSettingsAndMcpFiles 只验 JSON 合法,未断言 deny 正则示例(R158) |
| G2 | 未断言 systemAppend 示例(R148) |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 追加断言 | createsSettingsAndMcpFiles 读 settings.json 文本,断言含 `git push` 正则示例 + `systemAppend` 示例 |
| D2 | 理由 | 防 R148/R158 模板增强回归 |
