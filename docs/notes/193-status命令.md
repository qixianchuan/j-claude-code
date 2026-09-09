# 193 · 迭代:/status 状态一览命令(round 251)

> 迭代轮(2026-09-09)
> 依据:notes/192(D1/D2 方向)、官方 /status 语义(run immediately,notes/192 §1)。

---

## 1. 代码变更

| 文件 | 变更 |
|---|---|
| `Cli` REPL 分发 | `/init` 分支后插入 `/status` 分支 → `printStatus(...)` |
| `Cli.printStatus` | 新静态函数:provider/model、权限模式(bypass/plan/normal)、会话 id+消息数、上下文占用(TokenEstimator.statusText,200k 口径与 footer//model 一致)、主题(JCC_THEME env,缺省 default) |

## 2. 决策要点

| # | 决策 | 理由 |
|---|---|---|
| D1 | 最小集对齐官方 | version/model/account/connectivity 中 jcc 只有 model/会话概念;account/connectivity 无对应(notes/192 §3 D1) |
| D2 | 复用既有口径 | statusText(200_000) 与 /model 分支、footer 完全一致,不引入第二套估算口径 |
| D3 | 打印到 out | 与其它斜杠命令一致(PrintStream 注入,可测) |
| D4 | 不做 OAuth 状态 | ADR/notes/180 已评估:token 是 MCP 层运行期组件,resume/OAuth 状态耦合引入持久化复杂度;后续真机验证后再议 |

## 3. 影响面

- 区块模式 REPL 即时生效;TUI 模式输入走同层 reader 的场景不受影响(alt-screen 输入行提交斜杠命令走 Tui 自己的分发,后续 SP 迭代接)。
- /help 的 /status 行在 R252 验证轮补齐。
