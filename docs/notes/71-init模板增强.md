# 71 · /init 模板增强(round 74)

> 增强记录(2026-09-08)
> 目的:settings.json 模板加示例 deny 规则注释,帮助用户理解格式。
> 输入:Cli.handleInitCommand()(L607-626)审计。

---

## 1. 现状审计

| 维度 | 现状 |
|---|---|
| settings.json 模板 | `{"deny":[],"allow":[],"systemAppend":null}` — 空数组,无示例 |
| 问题 | 用户看到空数组不知道规则格式是什么 |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 模板改进 | settings.json 加注释示例(注释字段 JSON 不支持,用 `_example` 字段模拟) |
| D2 | 示例内容 | deny 示例: `Bash(rm -rf *)`;allow 示例: `Bash(git commit*)` |
| D3 | 实现位置 | handleInitCommand() 模板字符串 |
| D4 | 测试 | 验证生成的 settings.json 含 `_example` 字段 |
