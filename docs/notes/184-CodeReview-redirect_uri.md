# 184 · R234 Code Review——redirect_uri 端到端匹配缺陷(round 234)

> Code Review(2026-09-09)
> 范围:923b5d5..48eff6d(R219-R233,273+ 行 diff)。
> 结论:发现 1 个真实缺陷并修复;其余改动(/help、README、模板、formatDuration、[超时] 格式)无问题。

---

## 1. 缺陷:redirect_uri 不匹配(RFC 6749 §3.1.2.2)

| 位置 | 问题 |
|---|---|
| `OAuthFlow.exchangeCode`(R199) | L124 硬编码 `redirect_uri=http://127.0.0.1/callback`(无端口) |
| `OAuthCallbackServer.start()` | 绑定**随机端口**,实际回调 URL 为 `http://127.0.0.1:<port>/callback` |
| `OAuthTrigger.run`(R222) | `redirectUri` 变量赋值后从未使用(死赋值)——编译器不报警因为它是局部变量 |

OAuth 授权服务器要求 token 换取时的 redirect_uri 与授权请求**逐字节一致**;端口不同必然被拒(invalid_grant)。端到端流在最后一步必失败。

## 2. 修复决策

| # | 决策 | 内容 |
|---|---|---|
| D1 | exchangeCode 加 5 参重载 | `(tokenEndpoint, clientId, code, verifier, redirectUri)`;旧 4 参签名 `@Deprecated` 委托(传旧硬编码值,向后兼容) |
| D2 | OAuthTrigger 传真实回调 URL | 消除死赋值;redirect_uri 与 authorize 请求一致 |
| D3 | 测试钉语义 | OAuthIntegrationTest 补 redirectUriForwarded:mock token server 解析请求体,断言 form 里的 redirect_uri 等于传入值 |
| D4 | 授权 URL 补 redirect_uri | authorizeUrl 也应带 redirect_uri(授权服务器注册时校验);本轮一并加上 |
