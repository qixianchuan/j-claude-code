# 150 · MCP OAuth 测试(round 190)

> 测试补充(2026-09-09)
> 目的:为 R187-R189 三个新类补测试 —— OAuthFlow 纯函数 + OAuthCallbackServer。
> 依据:notes/147/149。

---

## 1. 测试清单

| 目标 | 测试 | 覆盖 |
|---|---|---|
| `OAuthFlow.parseChallenge` | 带引号/不带引号/无字段三例 | 头解析(D2) |
| `OAuthFlow.pkcePair` | verifier 43 字符 + challenge 非空 + 两调用不同 | PKCE 生成(D3) |
| `OAuthFlow.authorizeUrl` | 含 response_type/client_id/code_challenge_method=S256 | URL 组装(D4) |
| `OAuthCallbackServer.extractCode` | 首参/多参/缺失三例 | code 提取(D1) |
| `OAuthCallbackServer` 端到端 | start→HTTP GET /callback?code=xyz→awaitCode 返回 xyz | 生命周期(D2/D3) |

## 2. 设计要点

- OAuthFlow/OAuthCallbackServer 均包私有,测试放同包 `dev.jclaudecode.mcp`
- 端到端测试:本地起 server,用 JDK HttpClient GET 回调 URL 模拟授权重定向
