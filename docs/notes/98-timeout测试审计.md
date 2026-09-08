# 98 · BashTool timeout 超限提示测试覆盖审计(round 112)

> 测试审计(2026-09-08)
> 目的:确认 BashTool timeout 超限截断提示的测试覆盖完整。
> 输入:BashToolTimeoutWarningTest 审计。

---

## 1. 现状审计

| 测试 | 场景 | 断言 |
|---|---|---|
| overMaxTimeoutShowsWarning | timeout=999999999(远超上限600000) | 输出含"截断到" |
| withinMaxTimeoutNoWarning | timeout=5000(未超限) | 输出不含"截断到" |
| 超时终止提示(R29/R57) | 命令超时被杀 | BashTimeoutTest 覆盖 |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 范围控制 | 超限提示两分支(有/无)均已被测试覆盖,且与"截断到"断言精确匹配;无需新增 |
| D2 | 理由 | R57 引入的测试已完整;本轮仅做覆盖确认(与 R92 退出码审计同类) |
