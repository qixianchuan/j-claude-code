# 90 · JCC_SESSION_MAX_LINES 环境变量(round 96)

> 增强记录(2026-09-08)
> 目的:会话自动分段提示阈值可配置(原硬编码 500),并补 /help 说明。
> 输入:Cli.runRepl() L528-533 + help() env 段审计。

---

## 1. 现状审计

| 维度 | 现状 |
|---|---|
| 自动分段提示 | `lineCount > 500` 硬编码(notes/70 D1 提出可配置但当时未实现) |
| /help env 段 | 有 JCC_SESSION_OLD_DAYS;无 JCC_SESSION_MAX_LINES |
| 问题 | 阈值不可调;/help 文档与实际 env var 不一致 |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | env var | `JCC_SESSION_MAX_LINES` 控制阈值,默认 500;值 <=0 时禁用提示 |
| D2 | /help 补全 | env 段追加该变量说明 |
| D3 | 实现 | runRepl() 读 env + help() 补行 |
| D4 | 测试 | 全量回归(默认值行为不变) |
