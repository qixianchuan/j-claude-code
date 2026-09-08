# 149 · MCP OAuth 第三步——OAuthCallbackServer(round 189)

> 实现记录(2026-09-09)
> 目的:落地 R177(notes/144)草案改造点 #4 —— localhost 回调 server 接收授权 code。
> 依据:notes/144 + notes/147(OAuthFlow)。

---

## 1. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 新类 `OAuthCallbackServer` | 用 JDK 内置 `com.sun.net.httpserver.HttpServer` 起 localhost 随机端口,路径 `/callback` 接收 `?code=` |
| D2 | 同步等待 | `awaitCode(timeoutMs)` 阻塞到收到 code 或超时;返回 code 或 null |
| D3 | 生命周期 | `start()` 起 server 并返回回调 URL(供授权 URL 用);`close()` 停 server;重复 start 幂等 |
| D4 | 响应页 | 收到 code 后返回 "授权成功,可关闭此页";错误返回 400 |
| D5 | 范围控制 | 只接收 code 并返回;token 换取(access/refresh)留后续(notes/144 改造点 #4 后半) |
