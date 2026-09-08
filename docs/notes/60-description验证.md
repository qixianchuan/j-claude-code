# 60 · BashTool description 验证(round 61)

> 增强记录(2026-09-08)
> 目的:description 超过 200 字符时截断并提示;空时用 command 首行替代。
> 输入:BashTool.spec() + invoke()审计。

---

## 1. 现状审计

| 维度 | 现状 |
|---|---|
| description 参数 | ToolSpec 定义但 invoke() 未消费(只是传给模型) |
| 超长 description | 无验证——模型可传任意长度 |
| 空 description | 无回退——空字符串原样传递 |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 超长截断 | description > 200 字符时截断到 200 + 追加"..." |
| D2 | 空值回退 | description 为空/空白时自动用 command 首行替代 |
| D3 | 实现位置 | invoke() 开头:截断后写回 input 节点供下游使用 |
| D4 | 测试 | 超长截断/空值回退/正常保留 3 种场景 |
