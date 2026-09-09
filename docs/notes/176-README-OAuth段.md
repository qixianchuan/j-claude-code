# 176 · README 补 OAuth 说明段(round 224)

> 文档增强(2026-09-09)
> 目的:R222 新增 OAuthTrigger 后,README MCP 集成段补充 OAuth 自动授权说明。
> 依据:notes/174(OAuthTrigger)+notes/175(/help 同步先例)。

---

## 1. 现状审计

| 现状 | README MCP 集成段(L253-270) |
|---|---|
| 已有 | 配置示例含 `headers: {Authorization: Bearer xxx}`(隐式覆盖静态 Bearer) |
| 缺口 | 未提及 401 触发 OAuth 授权流(OAuthTrigger,notes/174) |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 补一段 | MCP 集成段配置示例后追加说明:受保护端点 401 时自动触发 OAuth 授权流(localhost 回调收 code→换取 token→自动附加 Bearer,含刷新) |
| D2 | 验证 | 无自动化测试(README 文档),依赖编译绿+手动一致性检查 |
