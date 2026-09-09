# 178 · /init settings.json 补 OAuth 示例(round 226)

> 文档增强(2026-09-09)
> 目的:R222 新增 OAuthTrigger 后,/init 生成的 settings.json 模板补充 OAuth 认证示例说明。
> 依据:notes/174(OAuthTrigger)+notes/129(/init 模板先例)。

---

## 1. 现状审计

| 现状 | /init settings.json 模板 |
|---|---|
| 已有 | deny 正则示例 + systemAppend 示例(R129/R147) |
| 缺口 | 未提及 MCP OAuth 认证配置(headers Authorization 示例) |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 模板补注释示例 | settings.json 模板的 mcpServers 相关位置补一行注释示例:OAuth 认证见 .mcp.json 的 headers Authorization(或 401 自动授权流) |
| D2 | 验证 | InitCommandTest 模板内容断言补 contains 新示例行 |
