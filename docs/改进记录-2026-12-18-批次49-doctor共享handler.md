# 第 49 批改进记录：`/doctor` 共享 handler（§2.8 第三阶段）

- **日期**：2026-12-18
- **基线**：`b25b2e8`（0.9.0，2868 例）
- **主题**：`/doctor` 静态项收集、参数校验与双端文案收口

## 背景

第 48 批后 `/doctor` 仍在 REPL `Cli.runRepl` 与 TUI `Fullscreen.hDoctor` 各自拼接子命令、收集静态自检项、校验非法参数并拼装用法文案；`/doctor net` 的连通性探测虽然按前端分别同步/后台执行，但静态项与错误文案不应有两份实现。

## 改动

1. 新增 `SlashHandlers.DoctorResult(List<Doctor.Item> items, boolean net, boolean argError, SlashOutput output)` 与 `SlashHandlers.doctor(Path cwd, ChatProvider provider, ToolRegistry tools, String arg)`：
   - 统一 `arg.strip()` 子命令解析与静态项 `Cli.doctorItems(cwd, provider, Cli.connectedMcpServers(tools))` 收集；
   - 非法参数返回双槽用法文案（REPL 带“检查”、TUI 无“检查”），保持既有双端差异；
   - 空参数与 `net` 返回 `Doctor.render(items)` 全文槽与 `Cli.doctorNotice(items)` 单行槽。
2. REPL 改走 `SlashHandlers.doctor`，`argError` 打印全文槽退出；`net` 仍在当前线程追加 `Doctor.connectivity` 后渲染，保持同步输出与用户主动出网语义。
3. TUI 改走同一 handler：立即显示 `notice` 静态摘要，`net` 仍起 `jcc-tui-doctor` 后台线程追加连通性结果并回写 `state.notice`，不阻塞渲染循环；删除重复参数校验与 `else if` 通知分支。
4. `SlashOutputTest` 扩至 19 例（+1：`doctorSharesStaticItemsAndUsageSlots`，覆盖静态项/双端摘要、`net` 标记与非法参数双槽文案）。

## 兼容性

- `/doctor` 静态自检项顺序、REPL `Doctor.render` 输出、TUI `doctorNotice` 单行摘要保持；`/doctor net` 仍只在显式参数时出网，REPL 同步 / TUI 异步行为不变。
- 非法子命令仍返回既有双端用法文案；`DoctorTest` / `SlashCommandMatrixTest` / `SlashCommandParityTest` 全部通过。

## 验证

- 全量测试：**2869 例（2865 通过 / 4 跳过）**，JaCoCo 门禁通过，`BUILD SUCCESS`；无 `-Xlint:all` 告警。
- 覆盖率：本地 CSV 43873/49109≈**89.34%**（四舍五入 89.3%；分支 78.9%）；`SlashHandlers` 956/1107 指令、132/165 分支；`Cli` 指令 4212/5413。pre-push 摘要以推送日志实测为准。
- 规模：主源 116 文件 / 31,364 行；测试 259 文件 / 38,862 行。
- 本批未重跑 PIT（全三包 PIT 基线仍待分片刷新）。

## 剩余

- §2.8 后续：`/model`、`/goal`、`/plan`、`/help` 等命令收口与 `Cli` 拆分。
- 全三包 PIT 分片基线刷新；提示词信任边界 / worktree 隔离；`LICENSE`、Gitee Release / CI、native exe 重建与签名。