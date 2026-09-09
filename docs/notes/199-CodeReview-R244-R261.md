# 199 · R244-R261 Code Review(round 262)

> Code Review(2026-09-09)
> 范围:bb65f31..HEAD(R244-R261,主代码 6 文件 + 测试 9 文件 + 文档),重点:编译、文档、注释。
> 方法:code_review 工具在本仓库路径仍报 "not a git repository"(已知问题),手动 git diff 深审。

---

## 1. 总体结论

主代码 diff 无正确性问题;测试 399/0 全绿(mvn test 复验)。发现 3 个注释/文档瑕疵,已修复。

## 2. 发现与处理

| # | 类型 | 位置 | 问题 | 处理 |
|---|---|---|---|---|
| R1 | 注释 | Cli.printStatus | "与 footer//model 一致口径"——斜杠笔误,应读作"footer、/model" | ✅ 改为"与 footer、/model 分支一致口径";顺带删方法后双空行 |
| R2 | 注释 | OAuthTrigger.DEFAULT_TIMEOUT_MS | javadoc 单位写"秒",字段名 _MS 且值=180000ms | ✅ 改"毫秒" |
| R3 | 注释 | VersionE2eTest 类 javadoc | 引用不存在的 notes/199(实为笔记 198 的 G22/G24) | ✅ 改 notes/198 |
| R4 | 确认 | CliConfig 9 参 | version 组件与 help 正交,所有工厂方法一致;测试经 parseArgs 工厂,无直接构造 | 无需改 |
| R5 | 确认 | OAuthTokenManager.applyToken | 无限期哨兵 Long.MAX_VALUE 与半周期 margin 逻辑正确;溢出安全(expires_in≤60 时 margin=expires_in/2) | 无需改 |
| R6 | 确认 | Session.transcriptLines | 包可见+List.copyOf 不可变快照,契约注释完备 | 无需改 |

## 3. 文档一致性

- ADR-012 与 notes/188/189 决策表述一致(哨兵 0/半周期 margin)。
- notes/196 修正后的基准(291-322ms)与 notes/197 表述一致。
- SRS v0.24 头部与 README 状态行已对齐(R261)。
