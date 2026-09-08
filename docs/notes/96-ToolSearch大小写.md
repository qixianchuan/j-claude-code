# 96 · ToolSearch 描述大小写不敏感测试(round 110)

> 测试补充(2026-09-08)
> 目的:补充 ToolSearch 描述匹配大小写不敏感的单元测试覆盖。
> 输入:ToolSearchToolTest 审计(已有 caseFoldingWorks 测试覆盖名称匹配)。

---

## 1. 现状审计

| 维度 | 现状 |
|---|---|
| 大小写折叠 | `query.toLowerCase(Locale.ROOT)` 后匹配(L69-75) |
| 名称匹配测试 | caseFoldingWorks 已覆盖 |
| 描述匹配测试 | 缺口——描述里含大写关键词的折叠匹配未单测 |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 新测试 | 描述含大写 "DATABASE" 的工具,用小写 "database" 查询应命中描述级 |
| D2 | 断言 | 输出含工具名且排在描述级 |
