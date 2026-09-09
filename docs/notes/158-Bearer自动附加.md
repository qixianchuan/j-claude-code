# 201 · HttpTransport Bearer 自动附加(round 201)

> 实现记录(2026-09-09)
> 目的:落地 R177(notes/144)草案改造点 #5——HttpTransport 发送请求前自动附加 Authorization: Bearer <token>。
> 依据:notes/157(OAuthTokenManager) + notes/148(HttpTransport headers 机制)。

---

## 1. 现状审计

| 维度 | 现状 |
|---|---|
| 手动 Bearer | 构造函数 `headers` 参数可传 Authorization(L161)——静态,无法自动刷新 |
| 自动 Bearer 需求 | OAuthTokenManager 缓存+刷新后,每轮请求前需从 manager.getBearerToken() 取当前有效 token 附加 |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 新构造参数 `tokenManager` | `HttpTransport(url, headers, tokenManager)`:若 tokenManager 非 null,每请求附加 `Authorization: Bearer <token>`(覆盖 headers 中的同名 key) |
| D2 | 向后兼容 | 旧构造 `HttpTransport(url, headers)` 保留;tokenManager=null 时行为不变 |
| D3 | 请求注入时机 | 在 `rawPost`/`openLegacyStream`/`maybeOpenGetStream` 中请求构建前调用 `injectAuth(builder)` |
