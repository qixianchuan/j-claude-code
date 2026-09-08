# 66 · /model 命令增强(round 68)

> 增强记录(2026-09-08)
> 目的:/model 无参时显示当前模型名和 token 限制信息。
> 输入:Cli.handleModelInput()(L420-428)审计。

---

## 1. 现状审计

| 维度 | 现状 |
|---|---|
| /model 无参 | 显示"当前模型: xxx"和"用法: /model <模型名>" |
| 缺口 | 不显示 token 限制(用户不知道上下文窗口多大) |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 显示内容 | 追加一行:`上下文窗口: ~N tokens(当前约 M 使用)` |
| D2 | Token 估算 | 复用 TokenEstimator.estimate() 计算当前消息数 |
| D3 | 实现位置 | handleModelInput() 无参分支 |
| D4 | 测试 | 验证 /model 无参输出含 token 信息 |
