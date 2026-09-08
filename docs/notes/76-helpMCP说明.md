# 80 · /help 补 MCP 配置说明(round 80)

> 文档增强(2026-09-08)
> 目的:MCP 配置行补充 server 命名示例,帮助用户理解格式。
> 输入:Cli.help() L840 审计。

---

## 1. 现状审计

| 维度 | 现状 |
|---|---|
| MCP 配置说明(L840) | 一行: `当前目录 .mcp.json 格式{...}` — 格式复杂,缺具体示例 |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 补充示例 | 在说明行后追加一行: `示例:{"mcpServers":{"github":{"command":"npx","args":["@modelcontextprotocol/server-github"]}}}` |
| D2 | 实现位置 | help() 内 MCP 配置说明行 |
| D3 | 测试 | 验证 help 输出含"MCP 配置"和"示例" |
