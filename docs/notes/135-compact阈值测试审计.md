# 135 · /compact 阈值文案测试审计(round 159)

> 测试审计(2026-09-08)
> 目的:确认 /compact 阈值文案(R120)的测试覆盖情况。
> 输入:CliReplTest.runReplHandlesCompactCommand(L114-131)+runRepl() L527-533 审计。

---

## 1. 现状审计

| 测试 | 覆盖 |
|---|---|
| runReplHandlesCompactCommand | 断言"无需压缩"或"继续对话"(/compact 命令路径) |
| 会话分段提示(R120) | runRepl 中 `lineCount > maxLines` → "阈值 M" |
| 缺口 | 阈值文案需 >500 条消息才触发,单元测试难以模拟 |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 范围控制 | 阈值文案在 runRepl 循环内,需完整 REPL+500+ 消息才能触发;集成测试场景不现实 |
| D2 | 替代覆盖 | runReplHandlesCompactCommand 已验证 /compact 命令路径;阈值文案通过代码审查确认 |
| D3 | 理由 | 单元测试无法模拟高消息数会话;阈值文案简单(String 拼接),风险极低 |
