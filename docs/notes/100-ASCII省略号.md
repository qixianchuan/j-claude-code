# 100 · BashTool 命令摘要截断后用 ASCII '...' (round 100)

> 修复记录(2026-09-08)
> 目的:BashTool 命令摘要截断后用 ASCII `...` 替换 Unicode `…`,兼容更多终端/日志系统。
> 输入:BashTool.invoke() L188 审计。

---

## 1. 现状审计

| 维度 | 现状 |
|---|---|
| 截断标记 | `…` (U+2026 HORIZONTAL ELLIPSIS) |
| 问题 | 部分终端/日志系统对 Unicode 省略号显示异常;`...` 是纯 ASCII 更可靠 |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 替换 | `…` → `...`(三个 ASCII 点) |
| D2 | 实现 | BashTool.invoke() 命令摘要截断处一行修改 |
