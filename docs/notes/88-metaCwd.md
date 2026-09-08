# 88 · 会话 meta 记录 cwd,resume 时校验路径(round 94)

> 增强记录(2026-09-08)
> 目的:会话 meta 记录创建时的 cwd,resume 时提示当前目录与创建目录不一致,避免误操作。
> 输入:Cli.metaFor()(L344-352)+ resumeSession()(L736-760)审计。

---

## 1. 现状审计

| 维度 | 现状 |
|---|---|
| meta 字段 | type/session_id/model/createdAt;无 cwd |
| resume | 从任意目录恢复会话,无目录一致性提示 |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | meta 加 cwd | metaFor() 追加 `cwd` 字段记录创建时工作目录 |
| D2 | resume 校验 | resume 时读 meta cwd,与当前 cwd 不一致时提示:`[提示] 该会话创建于 <cwd>,当前目录不同` |
| D3 | 容错 | meta 无 cwd 字段(旧会话)时静默跳过,不崩 |
| D4 | 实现 | metaFor() + resumeSession() 两处修改 |
| D5 | 测试 | 验证 metaFor 输出含 cwd 字段 |
