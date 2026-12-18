# 第 50 批改进记录：`/plan` 共享 handler 与 `SlashCommands` 注释校准（§2.8 第三阶段）

- **日期**：2026-12-18
- **基线**：`cc2a1e4`（0.9.0，2869 例）
- **主题**：`/plan` 双端切换/提示收口到 `SlashHandlers`，同步清理过时路由注释

## 背景

第 49 批后 `/plan` 的核心逻辑虽已集中在 `Fullscreen.planToggle`，但 REPL 仍保留 `planFeatures` 两套分支与 resume 提示拼接，TUI `hPlan` 仍自己取反 plan 状态再调用切换方法；另外 `SlashCommands` 类注释还停留在“handler 与输出仍在两侧各自完成”的旧口径，与第 43~49 批已收口 23 条命令的事实不符。

## 改动

1. `SlashHandlers` 新增 `planToggle(PermissionGate gate, boolean now)` 与 `plan(PermissionGate gate, boolean planFeatures)`：
   - 保持 bypass 互斥拒绝且不动 gate、开/关/拒绝文案逐字不变；
   - `planFeatures=false` 返回既有 resume 提示 `[/plan] resume 模式不支持 plan 切换;请用交互模式启动后再 /plan`；
   - TUI 固定传 `true`，不引入环境推断。
2. `Fullscreen.planToggle` 保留原 `public static` 签名并委托 `SlashHandlers.planToggle`；`Fullscreen.hPlan` 改取 `SlashHandlers.plan(gate, true).notice()`。
3. REPL `/plan` 合并 `planFeatures` 两个分支为单个 `if ("/plan".equals(cmd))`，调用 `SlashHandlers.plan(gate, planFeatures).printFull(out)`；保留字面量比较写法供 `SlashCommandParityTest` 源码抽取命令名。
4. 更新 `SlashCommands` 类注释为当前口径（第 43~50 批覆盖 24 条命令，剩余 `/model`、`/goal` 等状态/异步语义命令），并为 `DoctorResult.items()` 补可变副本说明。
5. `SlashOutputTest` 扩至 20 例（+1：`planSharesToggleTextAndResumeHint`，覆盖 resume 提示、开关切换与 notice 同文案）。

## 兼容性

- REPL/TUI `/plan` 输出文案、gate 切换语义与 bypass 互斥拒绝逻辑不变；`PlanToggleTest` 4 例直调 `Fullscreen.planToggle` 继续通过。
- `CliReplTest`、`BranchNoticeIntegrationTest`、`SlashCommandParityTest`、`SlashCommandMatrixTest`、`SlashCommandsTest` 全部通过。

## 验证

- 全量测试：**2870 例（2866 通过 / 4 跳过）**，JaCoCo 门禁通过，`BUILD SUCCESS`；无 `-Xlint:all` 告警。
- 覆盖率：本地 CSV 43865/49100≈**89.34%**（四舍五入 89.3%；分支 78.9%）；`SlashHandlers` 987/1138 指令、142/175 分支；`Cli` 指令 4192/5392。pre-push 摘要以推送日志实测为准。
- 规模：主源 116 文件 / 31,366 行；测试 259 文件 / 38,879 行。
- 本批未重跑 PIT（全三包 PIT 基线仍待分片刷新）。

## 剩余

- §2.8 后续：`/model`、`/goal`、`/help` 等命令收口与 `Cli` 拆分。
- 全三包 PIT 分片基线刷新；提示词信任边界 / worktree 隔离；`LICENSE`、Gitee Release / CI、native exe 重建与签名。