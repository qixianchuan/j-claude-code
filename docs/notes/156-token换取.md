# 156 · MCP OAuth token 换取(round 199)

> 实现记录(2026-09-09)
> 目的:落地 R177(notes/144)草案改造点 #4 后半——用 authorization code 换 access_token + refresh_token。
> 依据:RFC 6749 §4.1.3 + notes/147(OAuthFlow)。

---

## 1. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 新方法 `exchangeCode(tokenEndpoint, clientId, code, verifier)` | POST token endpoint,form-urlencoded body:grant_type=authorization_code+code+client_id+code_verifier+redirect_uri |
| D2 | 返回值 | `TokenPair` record:access_token + refresh_token + expires_in(秒) |
| D3 | 错误处理 | HTTP 非 200 或 JSON 缺 access_token → 抛 IOException(含响应体摘要) |
| D4 | 实现位置 | OAuthFlow 类内(与 parseChallenge/pkcePair/authorizeUrl 同源);token 交换是纯 HTTP,暂用 JDK HttpClient(不扩接口) |
