# 204 · 迭代:TUI /plan 接入——planToggle 单一口径(round 267)

> 迭代轮(2026-09-09)
> 依据:plan R267 行 + notes/201 §3 记录性遗留收口。

---

## 1. 学习结论

| 项 | 事实 |
|---|---|
| REPL /plan 口径(Cli L633-645) | toggle;**bypass 互斥**(ADR-003 D6:bypass 下写操作不询问,与 plan"阻止写"语义冲突,开启也白开→直接拒绝);文案两条 |
| gate 接口 | `isPlanMode()/setPlanMode(boolean)`、`isBypassAll()`(PermissionGate,dev.jclaudecode.tool 包) |
| TUI 接缝 | slashCommand(与 /status 同层);通知走 state.notice + dirty |

## 2. 变更

| 文件 | 变更 |
|---|---|
| `Fullscreen.slashCommand` | 加 `/plan` 分支:toggle 语义收敛到 planToggle 纯函数,notice 提示 |
| `Fullscreen.planToggle(gate, now)` | 新包私有纯函数:拒绝(bypass+开)返回提示不动 gate;否则切 gate 返回对应文案——与 REPL 逐字同口径 |

## 3. 决策

| # | 决策 | 理由 |
|---|---|---|
| D1 | 复刻 REPL 语义而非共享代码 | REPL 分支耦合 planFeatures/out;语义只有 6 行,复制+测试钉住比抽跨层函数更简单 |
| D2 | planToggle 返回 notice 文案 | 分支只管 state/dirty,语义(含拒绝不改 gate)可纯函数测试 |
| D3 | 互斥只约束"开启" | bypass 下关闭 plan 不受限(与 REPL 一致,测试钉住) |

## 4. 验证

- PlanToggleTest 4 例:开/关/bypass 拒绝(不改 gate)/bypass 下关仍生效。
- 全量 408 用例 0 失败(R263 的 400 → R266 的 404 → 本轮 408)。

## 5. 影响面

- CLI /plan 行为零改动;TUI 新增分支不影响既有分发(/exit /compact /theme /model /status 顺序不变)。
- 至此 notes/201 §3 记录性遗留仅剩 TUI /init(plan §5 明确不做)。
