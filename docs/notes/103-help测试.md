# 103 · /help 版本号+退出码表测试(round 117)

> 测试补充(2026-09-08)
> 目的:补充 /help 输出中版本号与退出码表的断言覆盖。
> 输入:CliHelpersTest.helpPrintsUsage 审计。

---

## 1. 现状审计

| 测试 | 覆盖 |
|---|---|
| helpPrintsUsage | 断言含 "jClaudeCode"(版本号前缀) |
| versionNeverBlank | 版本号非空 |
| 退出码表(R98) | **缺口**——"退出码:" 行未断言 |
| v0.5 亮点(R104) | **缺口**——"v0.5 亮点" 未断言 |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 追加断言 | helpPrintsUsage 补 `contains("退出码:")` + `contains("v0.5 亮点")` |
| D2 | 理由 | 防 R98/R104 的 help 内容回归丢失 |
