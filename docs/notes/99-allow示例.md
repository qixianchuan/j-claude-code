# 99 · /init settings.json allow 示例补全(round 113)

> 增强记录(2026-09-08)
> 目的:settings.json 模板 _example 段补全 allow 示例,展示多条规则写法。
> 输入:Cli.handleInitCommand() settings 模板审计。

---

## 1. 现状审计

| 维度 | 现状 |
|---|---|
| _example.deny | `["Bash(rm -rf *)"]`(R74 引入) |
| _example.allow | `["Bash(git commit*)"]`(R74 引入,单条) |
| 问题 | allow 只展示一条示例,用户不知道可写多条规则 |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 补全 allow | 追加第二条示例 `"Bash(npm test*)"`,展示数组可含多条规则 |
| D2 | 实现 | settingsTemplate _example.allow 一行修改 |
| D3 | 测试 | 全量回归(模板字符串变化不影响现有测试) |
