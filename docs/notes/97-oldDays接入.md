# 97 · JCC_SESSION_OLD_DAYS 接入 resume 阈值(round 111)

> 增强记录(2026-09-08)
> 目的:旧会话天数提示阈值可配置(原硬编码 30),复用已有 env var。
> 输入:Cli.resumeSession() L766-769 审计。

---

## 1. 现状审计

| 维度 | 现状 |
|---|---|
| 旧会话提示 | `if (ageDays > 30)` 硬编码(R62 引入) |
| env var | `JCC_SESSION_OLD_DAYS` 已在 /help 文档说明(默认30)但未接入代码 |
| 问题 | 文档与实现不一致——env var 存在但被忽略 |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 接入 env | 阈值读 `JCC_SESSION_OLD_DAYS`,默认 30;值 <=0 时禁用提示 |
| D2 | 实现 | resumeSession() 中 `ageDays > 30` 改为读 env |
| D3 | 测试 | 全量回归(默认行为不变) |
