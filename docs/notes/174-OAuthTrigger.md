# 174 · OAuthTrigger CLI 集成——端到端授权流(round 222)

> 增强记录(2026-09-09)
> 目的:把 R187-R201 的 OAuth 组件(OAuthFlow 纯函数 + OAuthCallbackServer + OAuthTokenManager)串成端到端授权触发流,供 CLI/MCP 连接失败时自动拉起授权。
> 依据:notes/147~158(MCP OAuth 分步落地)。

---

## 1. 现状审计

| 组件 | 现状 | 缺口 |
|---|---|---|
| OAuthFlow | parseChallenge/PKCE/authorizeUrl/exchangeCode/refreshToken 纯函数 | 无编排 |
| OAuthCallbackServer | localhost /callback 收 code | 无编排 |
| OAuthTokenManager | 缓存+刷新 | 需 startToken 注入 |
| HttpTransport | Bearer 自动附加(tokenManager) | 401 只报错,不触发授权 |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 新类 `OAuthTrigger` | 静态方法 `run(challengeUrl, tokenEndpoint, clientId, timeoutMs)`:起 callback server→组装 authorizeUrl→打印打开链接→awaitCode→exchangeCode→返回 TokenPair |
| D2 | 纯编排 | OAuthTrigger 只负责流程;不持有 token 状态(由调用方建 OAuthTokenManager 注入 HttpTransport) |
| D3 | 超时 | awaitCode 超时(默认 180s)→抛 IOException 提示用户重试 |
| D4 | 返回 | TokenPair(供调用方 startToken);失败抛 IOException |
