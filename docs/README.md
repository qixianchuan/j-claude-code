# 文档分层导航

> **先看这一条**：当前"还有什么没解决 / 当前基线是多少"只以
> [OPEN-ITEMS.md](OPEN-ITEMS.md) 为准；其它报告与笔记是当时快照，正文保留不删，
> 只通过头部校准行指向最新状态。

## 1. 当前权威（先看这一层）

| 文档 | 用途 |
|---|---|
| [OPEN-ITEMS.md](OPEN-ITEMS.md) | 当前挂账单一来源：待修项、已拍板决策、已收口清单、当前基线 |
| [srs.md](srs.md) | 需求规格与能力面总览 |
| [工程记录-迭代过程.md](工程记录-迭代过程.md) | 按时间记录每一轮/每一批的变化与验证数据 |
| [开发指南.md](开发指南.md) | 构建、测试、发布、纪律与常见陷阱 |
| [../README.md](../README.md) | 用户入口：功能表、命令表、环境变量、已知限制、文档导航 |
| [../README.en.md](../README.en.md) | English user entry (status & overview) |
| [../USAGE.md](../USAGE.md) | 使用说明与命令/参数细节 |
| [../CHANGELOG.md](../CHANGELOG.md) | 版本变更摘要 |

## 2. 迭代记录（只增不改，按时间读）

- `改进记录-2026-12-17-*.md`、`改进记录-2026-12-18-*.md` 等 —— 发布后质量收口与第 27~71 批改进记录（每批一份，含验证数据与残余）。
- [改进记录-流水线使用说明.md](改进记录-流水线使用说明.md) —— 改进记录初稿怎么用仓库内 `scripts/jclaude-batch-doc/` 流水线生成（含事实包、18 项校验、测试与外部 Coze 边界）。
- `code-review-2026-12-16-*.md`、`code-review-2026-12-17-*.md` —— 第 1~25 批分期 Code Review 报告（当时快照）。
- `code-review-*.md` 其余日期文件 —— 更早的专项审查与复核，结论以 [OPEN-ITEMS.md](OPEN-ITEMS.md) 为准。

## 3. 专题笔记与设计

- [notes/](notes) —— 430 篇按编号排列的设计/学习/实现笔记（编号 00~450）。
- [design/](design) —— 架构与设计文档。
- [plan/](plan) —— 阶段规划与方案。
- [软著/](软著) —— 软件著作权相关材料。

## 4. 仓库根目录配套

- `scripts/` —— 构建、发布、变异测试（`scripts/pitest.sh`）与 pre-push 门禁脚本；`scripts/jclaude-batch-doc/` 为改进记录本地流水线及 23 个 Python 单测（见其 [README](../scripts/jclaude-batch-doc/README.md)）。
- `.githooks/pre-push` —— 推送前在干净临时 worktree 跑全量测试的门禁。
- `.mvn/wrapper/` —— 固定 Maven Wrapper 版本并校验分发包 SHA-256。

## 5. 维护规则

1. **当前态只改权威层**：修复/决策落地后更新 `OPEN-ITEMS.md` 与 `工程记录-迭代过程.md`，旧报告正文不删。
2. **每批同步口径**：`README.md`、`README.en.md`、`USAGE.md`、`srs.md`、`OPEN-ITEMS.md`、`开发指南.md` 的版本/测试数保持与代码一致（`VersionE2eTest` 守护版本行）。
3. **迭代记录命名**：`改进记录-YYYY-MM-DD-批次N-主题.md` 或 `code-review-YYYY-MM-DD-批次N-主题.md`。
4. **链接必须可解析**：本索引中的相对链接由 `DocsIndexDisciplineTest` 做存在性校验。
