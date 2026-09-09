# 202 · MCP OAuth 集成测试(round 202)

> 测试补充(2026-09-09)
> 目的:为 R199-R201 三个新功能补端到端集成测试——code→token→Bearer 完整链路。
> 依据:notes/156(token 换取)+notes/157(令牌缓存)+notes/158(Bearer 附加)。

---

## 1. 测试清单

| 目标 | 测试 | 覆盖 |
|---|---|---|
| `OAuthFlow.exchangeCode` | 用 JDK HttpServer 模拟 token endpoint,断言返回正确 TokenPair | token 换取(D1) |
| `OAuthFlow.refreshToken` | 模拟 refresh endpoint,断言返回新 access_token | 刷新(D3) |
| `OAuthTokenManager` | startToken+getBearerToken 有效期内返回;invalidate 后抛 IOException | 缓存+失效 |
| `HttpTransport Bearer 附加` | FakeMcpServer 记录 Authorization 头,断言 Bearer 正确 | 自动附加(D1) |

## 2. 实现要点

- 模拟 token server:JDK HttpServer 起 localhost,返回 JSON `{"access_token":"...", "refresh_token":"...", "expires_in":3600}`
- 集成测试:tokenManager.getBearerToken() → HttpTransport → FakeMcpServer 记录 Authorization 头
