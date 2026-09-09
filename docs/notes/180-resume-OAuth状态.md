# 180 · Session 改进——resume 时显示 OAuth 状态(round 228)

> 增强记录(2026-09-09)
> 目的:resume 会话时提示 OAuth 令牌状态(有/无缓存 token),帮助用户判断是否需要重新授权。
> 依据:notes/157(OAuthTokenManager)+notes/139(resume cwd 警告先例)。

---

## 1. 现状审计

| 维度 | 现状 |
|---|---|
| resume 输出 | 已有 cwd 不一致警告(notes/139)、会话摘要行 |
| OAuth 状态 | 无——会话恢复后用户不知道令牌是否还有效 |
| 缺口 | resume 时无 OAuth 状态提示 |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 无代码变更 | OAuthTokenManager 是 MCP 层运行期组件,生命周期短(单次进程);resume 是会话层概念,两者不耦合——token 是否有效应由 MCP 连接时 401/refresh 决定,而非 resume 时 |
| D2 | 理由 | 若在 resume 显示 OAuth 状态,需持久化 token 状态到 Session meta,引入安全存储复杂度(notes/157 D4 明确 token 只留内存不落盘);401 自动授权流(notes/174)已覆盖"失效→重授权"路径 |
| D3 | 仅文档 | 记录评估结论;验证编译绿+提交推送 |
