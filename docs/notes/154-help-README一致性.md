# 154 · /help 与 README 使用说明书一致性审计(round 194)

> 审计记录(2026-09-09)
> 目的:/help 内置速查与 README 使用说明书(round 166 重写)的一致性核对。
> 方法:对比启动参数、斜杠命令、环境变量三清单。

---

## 1. 审计结果

| 维度 | /help | README | 差异 |
|---|---|---|---|
| 启动参数 | 5(--dangerously-skip-permissions/--model/--plan/--resume/--system-prompt) | 3(--dangerously-skip-permissions/--model/--resume) | README **缺 --plan/--system-prompt** |
| 斜杠命令 | 7(/exit//model//compact//plan//theme//init/ToolSearch) | 7 一致 | ✅ |
| 环境变量 | 11 | 17 | /help **缺 6**:OPENAI_API_KEY/OPENAI_BASE_URL/OPENAI_MODEL/JCC_MODEL/JCC_CONTEXT_LIMIT/JCC_AUTO_COMPACT_BUFFER |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | README 补参数 | 快速开始/启动参数处补 `--plan` 与 `--system-prompt`(与 /help 对齐) |
| D2 | /help 补环境变量 | 环境变量段补 OPENAI_* 3 项 + JCC_MODEL/JCC_CONTEXT_LIMIT/JCC_AUTO_COMPACT_BUFFER(与 README 对齐) |
| D3 | 验证 | 改后全量测试 + 文档一致性复核 |
