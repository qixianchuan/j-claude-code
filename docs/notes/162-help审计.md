# 162 · /help 审计(round 205)

> 审计记录(2026-09-09)
> 目的:审计 /help 内容是否覆盖所有新增命令与配置(MCP OAuth 相关)。
> 方法:对比 R187-R204 新增功能与 /help 当前内容。

---

## 1. 审计结果

| 新增功能(R187-R204) | /help 是否覆盖 | 备注 |
|---|---|---|
| OAuthFlow(头解析/PKCE/URL/refreshToken) | 未显式列出 | 纯函数内部,无需用户暴露 |
| OAuthTokenManager(令牌缓存) | 未显式列出 | 内部组件 |
| HttpTransport Bearer 自动附加 | 已隐式覆盖 | `/help MCP 配置`段说明 auth 支持 |
| exchangeCode/refreshToken | 未显式列出 | 内部 API |
| .mcp.json auth 配置 | 未显式说明 | 仅提"格式"示例,未提 auth 字段 |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | /help MCP 段补 auth 说明 | 在现有 MCP 配置示例旁补一行:支持 `"auth":{"flow":"oauth2"}` 字段(仅提示,未实现触发);或简化为"认证:需手动配置 Bearer 头" |
| D2 | 简化处理 | 本轮不加 OAuth 专用命令(MCP OAuth 未完整接入 CLI);仅在 MCP 配置段补一行认证提示 |
