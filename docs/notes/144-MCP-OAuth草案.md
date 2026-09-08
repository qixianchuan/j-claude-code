# 144 · MCP OAuth 实现草案(round 177)

> 实现草案(2026-09-08)
> 目的:把 R66(notes/64)学习转化为可执行的实现草案,明确改造点与步骤顺序。
> 依据:notes/64 + MCP spec(HTTP 传输 + OAuth2.0 扩展)。

---

## 1. 草案范围

| 维度 | 内容 |
|---|---|
| 目标 | MCP HTTP server 401 时触发 OAuth2.0 授权流(PKCE + localhost 回调) |
| 非目标 | stdio 传输认证 / refresh_token 持久化 / 多账号 |
| 前提 | 仅 Streamable HTTP(新)传输参与;旧 HTTP+SSE 探测 405 降级不参与 |

## 2. 改造点(按顺序)

| # | 位置 | 改动 | 复杂度 |
|---|---|---|---|
| 1 | `HttpTransport` | 发送请求前附加 `Authorization: Bearer <token>`(若缓存有) | 低 |
| 2 | `HttpTransport` | 响应 401 + `WWW-Authenticate: Bearer` 头 → 进入 OAuth 流程 | 低 |
| 3 | 新 `OAuthFlow` | 解析 `WWW-Authenticate` 获取 authorization endpoint;生成 PKCE code_verifier/challenge;打开浏览器授权 URL | 中 |
| 4 | 新 `OAuthCallbackServer` | localhost 随机端口起 HTTP server 接收 `?code=`;换 access_token + refresh_token | 中 |
| 5 | `OAuthFlow` | access_token 过期(401)时用 refresh_token 静默刷新;失败则重跑授权 | 中 |
| 6 | `McpClient` | 状态提示:授权中/成功/失败;失败不阻断非认证 server | 低 |

## 3. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | Token 生命周期 | 内存缓存 + refresh_token 自动刷新(notes/64 D2/D4);不落盘 |
| D2 | 回调 | localhost 随机端口 + PKCE(notes/64 D3) |
| D3 | 失败降级 | OAuth 失败仅对该 server 报错,不影响其他 server |
| D4 | 配置 | `.mcp.json` server 可选加 `"auth": {"flow": "oauth2"}`;缺省不触发 |

## 4. 风险与验证

| 项 | 说明 |
|---|---|
| 浏览器可用性 | CLI 环境可能无浏览器 → 打印授权 URL 让用户手动打开复制 code |
| 真机验证 | 需可达的公网 MCP server + OAuth 端点(当前网络不可达,留待) |
| 测试 | OAuthFlow 纯函数(头解析/PKCE 生成)+ callback server 本地起停两测试 |
