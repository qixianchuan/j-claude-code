# 231 · Code Review R264~R293(round 294)

> Code Review(2026-09-09)
> 范围:9a6d908..HEAD(三十轮,主代码 4 文件+脚本 1+测试 8+文档),重点:编译、文档、注释、代码质量。
> 方法:code_review 工具在本仓库路径仍报 "not a git repository"(已知问题),手动 git diff 深审(先例:notes/199)。

---

## 1. 总体结论

主代码 diff 无正确性问题;测试 417/0 全绿(mvn test 复验)。发现 2 处轻量缺陷,已修复。

## 2. 发现与处理

| # | 类型 | 位置 | 问题 | 处理 |
|---|---|---|---|---|
| R1 | 死代码 | Fullscreen /plan 分支 | `if (notice != null)` 判断恒真——planToggle 契约永不返回 null(拒绝也返回提示文案) | ✅ 删除判断,直接 `state.notice = planToggle(gate, now)` |
| R2 | 过时注释 | planToggle javadoc + 分支注释 | "与 REPL 同口径/复用本方法"是 R267 时的表述;R275 后 REPL **委托**本方法,"同口径"暗示两份实现,易误导 | ✅ 改"单一来源:REPL /plan 也委托本方法";@return 补"永不为 null" |
| R3 | 确认 | AgentLoop.resolveTools 缓存 | 版本号失效语义正确;cacheVersion 初值 -1 与 registry 0 起点错开,首调必重算;与 ToolRegistry"非线程安全"约定一致(同线程消费) | 无需改 |
| R4 | 确认 | Cli /plan 委托 | planFeatures 门控保留(REPL /plan 仅 plan 特性启用时可达),行为与 R263 前一致 | 无需改 |
| R5 | 确认 | release.sh 校验和 | `(cd target && sha256sum …)` 子 shell 不污染工作目录;dist 阶段原逻辑未动 | 无需改 |
| R6 | 确认 | 测试新增面 | stderr 捕获 finally 恢复、System.err 并发窗口(仅本测试进程内)、assertSame 缓存断言、0 参分支双断言——均无污染 | 无需改 |

## 3. 文档一致性抽查

- notes/205/211/215 等决策与代码注释回指一致(G29 单一来源表述本轮同步修正为"委托")。
- SRS v0.30 / README 状态行数字为实测口径(份数纪律生效)。
