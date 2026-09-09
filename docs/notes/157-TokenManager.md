# 157 · OAuthTokenManager 令牌缓存+刷新(round 200)

> 实现记录(2026-09-09)
> 目的:落地 R177(notes/144)草案改造点 #5——access_token 过期时用 refresh_token 静默刷新。
> 依据:RFC 6749 §1.5 + notes/156(TokenPair)。

---

## 1. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 新类 `OAuthTokenManager` | 包私有;内存缓存 TokenPair;提供 `getBearerToken()` 返回当前有效 token |
| D2 | 过期判断 | `accessToken != null && System.currentTimeMillis() < expiresAt - 60s 余量` → 直接返回 |
| D3 | 刷新逻辑 | 过期或缺 token → 若有 refresh_token 则用 refresh_token 调 tokenEndpoint → 更新缓存 |
| D4 | 刷新失败 | 重置缓存,抛 IOException(含"请重新授权"提示);调用方可捕获触发完整授权流 |
| D5 | 配置 | 构造参数:tokenEndpoint + clientId;startToken(tokenPair) 手动注入初始 token |
