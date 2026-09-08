# 63 · max_turns 退出信息优化(round 64)

> 增强记录(2026-09-08)
> 目的:AgentLoop max_turns 退出时追加帮助提示,引导用户继续。
> 输入:AgentLoop.runOnce() max_turns 检测审计。

---

## 1. 现状审计

| 维度 | 现状 |
|---|---|
| max_turns 退出 | TurnResult.stopReason="max_turns";无帮助提示 |
| 用户困惑 | 不知道为何停止,不知道可以继续描述任务 |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 提示内容 | 追加 `[已达 N 轮上限,请继续描述任务或 /compact 压缩上下文]` |
| D2 | 实现位置 | AgentLoop.runOnce() max_turns 返回时,通过 ToolObserver 输出提示 |
| D3 | 测试 | 验证 max_turns 时输出含"轮上限" |
