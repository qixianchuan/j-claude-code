# PLAN —— 从"输入"到"动手"的路线图

> ⚠️ **本文已过时(2026-09-07 注,2026-12-27 校准)**:这份 PLAN 停留在**阶段 6 / round 16** 的规划视角;
> 早期的"阶段 0~6"划分在 v0.1 立项后就已完成使命,此后改为**按轮次循环**推进,
> 再后来进入分期分批 Code Review 与发布后改进循环。本文的轮次与规划数字均为历史快照,不再维护。
>
> **要看当前基线与未结项,请读 [OPEN-ITEMS.md](OPEN-ITEMS.md)**;
> **要看分层入口与逐批索引,请读 [docs/README.md](README.md)**;
> **要看迭代过程,请读 [工程记录-迭代过程.md](工程记录-迭代过程.md)**;
> **要理解代码结构,请读 [ARCHITECTURE.md](ARCHITECTURE.md)**;要动手改代码请看 [开发指南.md](开发指南.md)。
>
> 以下原文保留,用于追溯项目最初是如何从"零"规划到 v0.1 的。
>
> **补注(2026-11-14 第 4 批)**:本提示写于 2026-09-07,其中的 `round 29` / `notes 31` /
> 「节奏表 1~29 轮」「第 30~33 轮规划」**亦均为历史值**;当前进度以
> [工程记录「当前位置」](工程记录-迭代过程.md) 与 [OPEN-ITEMS.md](OPEN-ITEMS.md) 为准。

> 更新:2026-09-06
> 原则:先输入,后输出;每步先读后想,最后动手验证;每阶段结束 git 提交。
> 当前状态:阶段 0、1、2 已完成;v0.2/v0.3 全部落地;v0.4 全屏 TUI SP2a 已实现(round 16,Keys/UiState/Layout/
> Fullscreen + jline-terminal + Cli 双轨,SRS v0.13)。下一轮:SP2b(工具面板/键位/权限 UX)或 GraalVM 原生构建验证。

## 学习进度总览(输入已入库 docs/notes/)

| # | 笔记 | 内容 | 状态 |
|---|---|---|---|
| 01 | 概念地基 | agent loop 权威定义、消息生命周期、工具分类、权限模型、Claude Code 系统地图 | ✅ |
| 02 | 压缩与工具契约 | 五层压缩架构、token budget、Tool 接口形状、Edit/Bash 契约 | ✅ |
| 03 | opencode 压缩对照 | V1 prune + V2 compact 实现对照,提炼 6 条共同本质 | ✅ |
| 04 | (可选)工具与权限横评 | opencode tool registry/authorize + aider 补丁格式 | ⬜ |

## 下一阶段:按序推进(每步都有验收标准)

### 阶段 2b — 输入收尾:工具注册/权限裁决/补丁策略横评(半天)

- 读:opencode 的 tool registry 与 authorize/权限裁决顺序;对照 notes/02 §D 的 Tool 接口
- 读:aider 的三种 edit 格式(search/replace、diff、整文件)与 repo map 思路(一句话能说清每种策略的取舍即可)
- 产出:`docs/notes/04-工具与权限横评.md`
- **验收**:能说清 ① 权限裁决的检查顺序(允许/拒绝/模式/会话记忆)② 三种补丁策略各适合什么场景 ③ 大输出/只读标记怎么影响执行调度

### 阶段 3 — 设计收敛:把 4 份笔记收敛成决策记录(半天)

- 动作:基于笔记而非拍脑袋,把 j-claude-code 的关键决策写成 ADR(架构决策记录),例如:
  - ADR-001 消息/会话数据模型(5 种消息 + JSONL)
  - ADR-002 压缩策略(MVP 只做全量总结 + recent 保留,参照 notes/03 §4)
  - ADR-003 工具框架(Tool record + 能力标记:只读/并发安全/破坏性;权限派生)
  - ADR-004 Edit/Bash 契约(read-before-write + mtime 校验;输出落盘路径)
- 产出:`docs/design/ADR-*.md`(旧 `docs/design-ideas.md` 标记为 superseded)
- **验收**:每个 ADR 的每个决策点都能回指 notes/ 里的来源章节;没有一条是"我猜的"

### 阶段 4 — 最小 loop spike:验证理解(半天~1 天,Java)

- 动作:在 `study/` 目录建独立小工程(不入 j-claude-code 主仓库):
  - Anthropic Messages API 流式 + tool_use 解析
  - Bash + Read 两个工具 + 权限确认(只读自动,命令逐条问)
  - 粗 token 估算 + 简化压缩
- 目的:把 notes 里的认知跑成真东西,暴露"以为懂了其实没懂"的点
- **验收**:让它在一个真实小仓库完成"读文件 → 改 bug → 跑测试"的闭环任务(哪怕命令手点确认)

### 阶段 5 — 立项 MVP:v0.1 骨架(1~2 天)

- 动作:回到 j-claude-code 主仓库,按 ADR 建正式骨架
  - 模块:agent loop / tool / session / context / tui(最小)
  - 会话 JSONL、`--resume`
- **验收**:v0.1 验收清单 = 能在这个仓库里完成阶段 4 的同一任务 + 可 resume + 文档齐(README 补真内容)

### 阶段 6(远期,按需) — v0.2+ :权限白名单/plan mode/MCP/多 provider/GraalVM 打包

## 待用户拍板的问题(影响阶段优先级)

1. 目标定位仍是最大分叉:**学习型**(阶段 3 可简化,直接冲 spike)/ **工具型**(阶段 3 的 ADR 要认真做)
2. 模型通路:MVP 直连 Anthropic,还是先做 provider 抽象(影响 spike 代码结构)
3. TUI 野心:纯文本回显先行,还是第一版就要区块式交互 UI

## 已踩的坑(备忘)

- 本机到 GitHub 直连不稳(connection reset):git clone 不可用 → 学习资料走 `api.github.com`(curl 需 `--ssl-no-revoke`)拉 blob 解码,或 jsdelivr(未缓存文件会回源被墙,不稳)
- `/tmp` 在 Windows Git Bash + 原生 python 下不互通 → 工作目录内用相对路径
- Gitee 推送正常(origin = gitee:qixianchuan/j-claude-code),每次 docs 变更后提交推送
