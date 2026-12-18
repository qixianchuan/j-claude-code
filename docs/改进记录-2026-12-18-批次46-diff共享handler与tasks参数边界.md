# 第 46 批改进记录：/diff 共享 handler 与 /tasks 参数边界（§2.8 第三阶段）

- **日期**：2026-12-18
- **基线**：`549b00e`（0.9.0，2865 例）
- **主题**：`/diff` 迁移到 `SlashHandlers`，并收紧 `/tasks kill` 词法边界

## 背景

第 45 批后仍有 `/diff` 在 REPL/TUI 两端各自处理参数、检查点判空与异常；另外第 43 批合并 `/tasks` 时引用了 `arg.startsWith("kill")`，会把 `/tasks killer` 这类普通参数误判为 `kill` 用法按终止分支报错。本批一并收口。

## 改动

1. `SlashHandlers.diff(Path cwd, Checkpoints checkpoints, String arg, boolean includeFull)`：
   - REPL 传 `includeFull=true` 取 full 槽：无参数走 `ChangeDiff.render`，带路径走 `ChangeDiff.renderFile`，空检查点给降级提示，`RuntimeException` 统一包装为 `[diff 失败] ...`；
   - TUI 传 `includeFull=false` 只取 notice 槽：带路径只给“TUI 仅支持 /diff 会话总览”提示，空检查点给既有降级提示，否则走 `ChangeDiff.summary`（异常包装为 `(diff 失败: ...)`）；**不计算会被 TUI 丢弃的全文**，full 槽回落为 notice。
2. `Cli.runRepl` 的 `/diff` 分支与 `Fullscreen.hDiff` 均改为调用 `SlashHandlers.diff(...)`，各取所需槽位。
3. `/tasks` 参数解析改为 `arg.equals("kill") || arg.startsWith("kill ")`：仅 `kill` 整词及其后带空白参数时进入终止分支；`/tasks killer` 等仍走后台任务列表。
4. `SlashOutputTest` 扩至 17 例：新增 `/diff` 双槽/降级/带路径/TUI 免全文断言，`/tasks` 测试补 `/tasks killer` 仍走列表的断言。

## 兼容性

- `/diff` 两端提示与异常文案保持原有前缀（REPL `[diff 失败]`、TUI `(尚无检查点 —— 先运行一个任务)` 与 `(TUI 仅支持 /diff 会话总览;单文件明细请在 REPL 执行 /diff …)`）。
- `/tasks kill` / `/tasks kill abc` 仍返回原用法提示；`/tasks xyz` / `/tasks killer` 仍为任务列表。
- 既有 `ChangeDiffTest` / `CliReplTest` / `BranchNoticeIntegrationTest` / `SlashCommandMatrixTest` / `SlashCommandParityTest` 全部通过。

## 验证

- 全量测试：**2866 例（2862 通过 / 4 跳过）**，JaCoCo 门禁通过，`BUILD SUCCESS`；无 `-Xlint:all` 告警。
- 覆盖率：总指令覆盖率 **保持 89.1%**（pre-push 实测；本地 CSV 43692/49007≈89.16%，四舍五入 89.2%；分支 78.7%）；`SlashHandlers` 789/936 指令、107/135 分支；`Cli` 指令 4210/5462；`Fullscreen` 指令 2298/3093。
- 规模：主源 116 文件 / 31,327 行；测试 259 文件 / 38,797 行。
- 本批未重跑 PIT（全三包 PIT 基线仍待分片刷新）。

## 剩余

- §2.8 后续：其余状态/异步命令 handler 合并（`/models`、`/model`、`/doctor net`、`/goal`、`/theme` 等）与 `Cli` 拆分。
- 全三包 PIT 分片基线刷新；提示词信任边界 / worktree 隔离；`LICENSE`、Gitee Release / CI、native exe 重建与签名。