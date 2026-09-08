# 73 · /model 显示 token 百分比(round 76)

> 增强记录(2026-09-08)
> 目的:/model 无参时显示当前 token 使用百分比。
> 输入:Cli.handleModelInput()(L420-428)审计。

---

## 1. 现状审计

| 维度 | 现状 |
|---|---|
| /model 无参 | 显示模型名+用法+快捷提示;无 token 信息 |
| 缺口 | 用户不知道当前 token 使用比例 |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 显示内容 | 追加一行:`token 用量: ~N tokens(X.X% of 200000)` |
| D2 | 实现方式 | handleModelInput() 无参时,用 TokenEstimator.estimate() 计算当前 token 数 |
| D3 | 限制 | 需要 session 引用;handleModelInput() 无 session,改为在调用方(runRepl)传入 |
| D4 | 测试 | 验证 /model 输出含 token 信息 |
