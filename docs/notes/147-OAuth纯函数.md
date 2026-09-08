# 147 · MCP OAuth 第一步——OAuthFlow 纯函数(round 187)

> 实现记录(2026-09-09)
> 目的:落地 R177(notes/144)草案改造点 #2/#3 的纯函数部分 —— WWW-Authenticate 头解析 + PKCE 生成。
> 依据:notes/144(6 改造点)+ MCP OAuth 规范。

---

## 1. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 新类 `OAuthFlow` | 包私有纯函数容器:头解析、PKCE 生成、授权 URL 组装(无 IO,便于测试) |
| D2 | `parseChallenge(String wwwAuthenticate)` | 解析 `Bearer authorization_endpoint="..."` → 返回 endpoint URL 或 null |
| D3 | `pkcePair()` | 生成 code_verifier(43 字符 RFC7636)+ code_challenge(SHA-256 base64url) |
| D4 | `authorizeUrl(endpoint, clientId, verifier)` | 组装 `?response_type=code&client_id=...&code_challenge=...&code_challenge_method=S256` |
| D5 | 范围控制 | 本轮只做纯函数;HttpTransport 接线(Bearer/401)留 R188,回调 server 留 R189 |

## 2. 实现要点

- 依赖:纯 JDK(`java.security.MessageDigest` + `Base64`),无第三方
- 头解析容错:找不到 `authorization_endpoint=` 返回 null;值去引号
- PKCE:verifier 用 `SecureRandom` 生成 32 字节 → base64url 去 padding
