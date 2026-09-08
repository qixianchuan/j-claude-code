# 101 · /model 无参输出 token 百分比(round 115)

> 增强记录(2026-09-08)
> 目的:/model 无参时也显示当前 token 用量(此前仅切换模型后显示)。
> 输入:Cli.runRepl() /model 分支审计。

---

## 1. 现状审计

| 维度 | 现状 |
|---|---|
| 切换模型后(notes/73) | 输出 token 用量(statusText) |
| /model 无参 | 仅 handleModelInput 打印模型信息+用法+可用列表,无 token 用量 |
| 缺口 | 用户查 /model 看不到当前上下文占用 |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 无参分支 | runRepl 中 `switched != provider` 的 else 分支补 statusText 输出 |
| D2 | 理由 | 复用 notes/73 的 statusText,不重复造轮子 |
| D3 | 测试 | 全量回归(输出追加不影响既有断言) |
