# 134 · /init deny 正则示例(round 158)

> 增强记录(2026-09-08)
> 目的:settings.json 模板 _example deny 段补正则语法示例,帮用户理解 deny 规则格式。
> 输入:Cli.handleInitCommand() settings 模板审计。

---

## 1. 现状审计

| 维度 | 现状 |
|---|---|
| _example.deny | `["Bash(rm -rf *)"]` |
| 问题 | 仅展示通配符语法,用户不知道可写正则表达式 |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 补正则示例 | deny 追加第二条 `Bash(/^git push .*/)` 展示正则语法 |
| D2 | 实现 | settingsTemplate _example.deny 一行修改 |
| D3 | 测试 | 验证 /init 生成的 settings.json 含正则示例 |
