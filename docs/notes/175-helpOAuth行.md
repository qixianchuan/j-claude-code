# 175 · /help 补 OAuth 说明行(round 223)

> 文档增强(2026-09-09)
> 目的:R222 新增 OAuthTrigger 端到端授权流后,/help 的 MCP 段补充 OAuth 自动授权说明。
> 依据:notes/174(OAuthTrigger)+notes/205(/help 审计先例)。

---

## 1. 现状审计

| 现状 | /help MCP 段 |
|---|---|
| R205 已加认证行 | "认证:支持 Authorization 头(如 OAuth Bearer token);HTTP 传输时构造 headers 传入即可(notes/201)" |
| 缺口 | 未提及 401 时自动授权触发(OAuthTrigger,notes/174) |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 补一行 | MCP 认证行后追加:"401 时可触发 OAuth 授权流(自动开 localhost 回调收 code→换取 token→自动附加 Bearer)" |
| D2 | 验证 | CliHelpersTest.helpPrintsUsage 补 contains("OAuth 授权流")断言 |
