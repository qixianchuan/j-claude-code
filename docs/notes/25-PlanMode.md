# 25 · Plan Mode 学习(方向3)

> 学习记录(2026-09-06)
> 目的:给 jcc 加 plan mode(规划 → 用户确认 → 执行),学透官方语义再设计。
> 输入来源:官方 Permission modes 文档(code.claude.com/docs/en/permission-modes,本次精读)。

---

## 1. 官方语义:plan 是"权限模式"而非独立功能

Claude Code 的模式体系(Shift+Tab 循环):`default → acceptEdits → plan`(可选再加
auto/bypass)。plan 是**权限模式**,不是 UI 状态机。

| 模式 | 免问执行 | 适用 |
|---|---|---|
| default | 只读 | 一般/敏感工作 |
| acceptEdits | 读 + 文件编辑 + 常见文件系统命令(mkdir/touch/mv/cp) | 迭代已有代码 |
| **plan** | **只读 + classifier 批准的探索命令**(auto 可用时);**不改源文件** | 改代码前先摸清代码库 |
| auto | 全部(带后台安全检查) | 长任务 |
| dontAsk | 仅预批准工具 | CI |
| bypassPermissions | 全部(隔离容器/VMs 专用) | 高风险 |

**plan 的核心定义**:
- Claude **读文件、跑只读 shell 探索、写出计划**,但**不改动源码**
- 计划完成后呈现给用户,问如何继续(三个选项):
  1. **Yes, use auto mode** / auto-accept edits —— 批准并切到执行模式
  2. **Yes, manually approve edits** —— 批准但逐条确认
  3. **No, keep planning** —— 留在 plan 模式继续改计划
- 批准 = **退出 plan 模式**进入对应执行模式,开始真正改代码
- 再次规划:Shift+Tab 切回,或下条消息前缀 `/plan`

**入口**:CLI `--permission-mode plan`(会话启动即 plan);会话内 Shift+Tab;单条 `/plan`。

## 2. 对我们 jcc 的映射(现状审计)

| 官方 | jcc 现状 | 差距 |
|---|---|---|
| 权限模式切换 | 仅 bypass 布尔(--dangerously-skip-permissions) | 需 mode 概念 |
| plan:只读探索不改写 | 权限门已有 readOnly 自动放行 + ASK 裁决 | 需"plan 模式下写操作一律拦截/搁置" |
| 计划产出 + 用户确认 | 无 | 需 PlanSession(收集规划 → 呈现 → 三选一) |
| 批准后进入执行 | 无 | 需状态迁移 |

**关键设计约束**(来自官方语义):
1. plan 不是新 agent/新 loop —— **同一 loop,权限门策略不同**。写工具(Edit/Write/Bash 写命令)
   在 plan 模式下:拦下,不入模型工具结果?还是记录计划?—— 官方是"blocked until approve"。
   我们的做法:plan 模式下写工具命中 → 返回 is_error("plan 模式禁止修改,已阻止;请继续规划或 /plan 结束后批准")?
   —— 不对:官方允许模型"提出计划",模型是用工具做探索,然后**用文本**写出计划。计划本身不是工具输出。
2. 计划呈现 = 模型最终文本(纯文本回复),用户审批 = 交互层 y/n + 后续模式选择。
3. 状态机:INTERACTIVE 普通模式 ↔ PLAN 模式。仅交互 TUI/CLI 有意义(headless -p 直接执行,不引入 plan)。

## 3. 设计决策(v0.4+ 范围,克制)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 模式范围 | 交互/全屏 TUI 支持;headless(-p)不引入(CI 语义保持直行) |
| D2 | 进入方式 | ① `/plan` 斜杠命令(会话中随时切) ② 启动 `--plan` 旗标(等效官方 --permission-mode plan) |
| D3 | plan 下写拦截 | PermissionGate 增 plan 模式:写工具(Edit/Write/Bash 写命令)在 plan 下**直接 DENIED**(is_error 回模型,提示"plan 模式禁止修改");只读工具照常 |
| D4 | 计划呈现 | 模型最后一条文本回复即计划(不强解析结构);交互层在 end_turn 后询问"批准执行?"(y=执行退出 plan / n=继续 plan / 其它=继续聊) |
| D5 | 退出与迁移 | 批准后自动退出 plan(模式回 normal,后续轮可正常写);不自动切换 provider |
| D6 | 无 bypass 特例 | plan 模式与 bypass 互斥:bypass 时不进 plan(或 plan 失效) |

**实现落点**(预计):
- `PermissionGate` 加 `planMode` 布尔 + 裁决第 2.5 步(plan 下非只读 → DENIED)
- `AgentLoop` 或 `Cli` 持有 mode;`/plan` 切换 + 轮末询问审批
- 纯文本计划 → 无需 schema;模型用自然语言列改动(工具探索已经提供证据)
- 单测:plan 下 EditTool/Bash 写被拒、Read 放行;Cli 审批流(可注入 approver 断言)

## 4. 边界与范围

**做**:plan 模式状态机(进入/写拦截/审批退出)、`/plan` + `--plan`、审批三选项(y/n/继续)。
**不做**:classifier 自动批准探索命令(官方 auto 能力,依赖分类模型——我们用"只读命令集"
静态判定,免问集合 = 现有内置只读命令,plan 下与 normal 一致);Shift+Tab 键位绑定
(TUI 键表已有 Shift+Tab 冲突待查,先只做 /plan 命令)。

## 5. 落地映射(→ SRS / ADR)

| 学到 | 落地 |
|---|---|
| plan = 权限模式 | SRS 新 FR(plan mode:P1)+ PermissionGate.planMode |
| 写拦截 + 只读放行 | 权限门裁决补 plan 分支(notes/04 决策树第 2.5 步) |
| 审批三选项 | Cli/Fullscreen 交互:y=批准退出 / n=继续 plan |
| /plan + --plan | Cli 命令表 + 启动旗标 |
| 参考实现 | ADR-011(若实现时值得)或并入 ADR-003 修订 |
