# 70 · Session 自动分段提示(round 72)

> 增强记录(2026-09-08)
> 目的:Session 超过 1000 行时提示"建议 /compact"。
> 输入:Cli.runRepl() + Session.lines() 审计。

---

## 1. 现状审计

| 维度 | 现状 |
|---|---|
| Session 文件 | JSONL 格式,每条消息一行;无自动分段 |
| 长会话 | 用户手动 /compact;不知道何时该压缩 |
| 缺口 | 超 1000 行时无提示,用户可能忘记压缩导致上下文溢出 |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 阈值 | 1000 行(可 env JCC_SESSION_COMPACT_LINES 覆盖) |
| D2 | 提示时机 | 每轮 runOnce 之后检查;超过阈值时追加提示 |
| D3 | 提示文案 | `[会话已达 N 行,建议 /compact 压缩上下文]` |
| D4 | 实现位置 | Cli.runRepl() 内 result 获取后检查 session.transcript 行数 |
| D5 | 测试 | 验证超阈值输出含"建议 /compact" |
