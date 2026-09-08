# 148 · MCP OAuth 第二步——HttpTransport Bearer 附加 + 401 检测(round 188)

> 实现记录(2026-09-09)
> 目的:落地 R177(notes/144)草案改造点 #1/#2 —— Bearer 头附加 + 401 WWW-Authenticate 检测。
> 依据:notes/144 + notes/147(OAuthFlow.parseChallenge)。

---

## 1. 现状审计

| 改造点 | 现状 |
|---|---|
| #1 Bearer 附加 | 构造函数已支持 `headers` 参数(如 Authorization),请求构建时附加(L311-313/458-460)——**已就绪** |
| #2 401 检测 | L439-441:`401/403/5xx → 不降级,直接报错`——**未解析 WWW-Authenticate 头** |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 401 增强 | 401 时用 `OAuthFlow.parseChallenge(WWW-Authenticate)` 解析;命中 authorization_endpoint → 报错附 OAuth 提示;未命中维持原错误 |
| D2 | Bearer 附加验证 | HttpTransportIntegrationTest 补"自定义头(Authorization)被实际发出"断言 |
| D3 | 范围控制 | 触发完整 OAuth 授权流(浏览器/callback)留 R189+;本轮只做检测与可读报错 |
