# 82 · BashTool 输出显示耗时(round 82)

> 增强记录(2026-09-08)
> 目的:BashTool 输出结果中显示命令执行耗时(毫秒)。
> 输入:BashTool.invoke() 审计。

---

## 1. 现状审计

| 维度 | 现状 |
|---|---|
| 输出格式 | `$ <command>\n[stdout]\n[stderr]\n[exit N]` |
| 耗时信息 | 无——用户不知道命令跑了多久 |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 格式 | `[exit N]` 后追加`[耗时 Xms]` |
| D2 | 实现 | invoke() 内 process.waitFor() 前后 nanoTime 计时 |
| D3 | 测试 | 验证输出含"耗时" |
