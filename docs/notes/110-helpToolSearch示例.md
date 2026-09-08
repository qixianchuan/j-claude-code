# 110 · /help ToolSearch 搜索示例(round 128)

> 文档增强(2026-09-08)
> 目的:/help 中 ToolSearch 条目补充具体搜索示例,帮助用户理解用法。
> 输入:Cli.help() ToolSearch 条目审计。

---

## 1. 现状审计

| 维度 | 现状 |
|---|---|
| ToolSearch 条目 | `ToolSearch <关键词> 搜索工具能力(工具多时按名称/描述匹配)` |
| 缺口 | 无示例,用户不知搜什么关键词 |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 追加示例 | `示例: ToolSearch search → 匹配名称或描述含 "search" 的工具` |
| D2 | 实现位置 | help() ToolSearch 条目后追加一行 |
| D3 | 测试 | 验证 help 输出含 "示例: ToolSearch" |
