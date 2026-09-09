# 163 · README 审计(round 206)

> 审计记录(2026-09-09)
> 目的:审计 README 使用说明书是否覆盖 R187-R205 新增的 MCP OAuth 功能。
> 方法:对比 R187-R205 新增功能与 README 当前内容。

---

## 1. 审计结果

| 新增功能(R187-R205) | README 现状 | 差距 |
|---|---|---|
| MCP OAuth(token 换取/刷新/Bearer 自动附加) | README MCP 段已有 `headers: {Authorization: Bearer xxx}` 示例 | **已隐式覆盖**——headers 示例直接展示了 Bearer 用法 |
| 401 OAuth 提示 | 内部错误消息,无需文档化 | 无需 |
| OAuthTokenManager(令牌缓存) | 内部实现,用户不可见 | 无需 |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 无代码变更 | README 已通过 headers 示例隐式覆盖 Bearer 用法;OAuth 内部实现无需文档化 |
| D2 | 理由 | MCP OAuth 完整链路(code→token→Bearer)是内部实现,用户只需配置 headers 或未来通过 .mcp.json auth 字段 |
