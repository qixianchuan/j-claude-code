# 201 · 迭代:/status 接入 TUI——statusLines 单一口径(round 263)

> 迭代轮(2026-09-09)
> 依据:notes/200(D1 接缝/D2 输出内容/D3 复用/D4 测试)。**G21 闭环**。

---

## 1. 代码变更

| 文件 | 变更 |
|---|---|
| `Cli.statusLines(...)` | 新公共静态函数:5 行固定结构(provider/model、权限模式、会话、上下文占用、主题),不含 [status] 头;theme 由调用方传入(notes/200 D3) |
| `Cli.printStatus` | 委托 statusLines,行为不变(头行+缩进仍由 printStatus 负责) |
| `Fullscreen.slashCommand` | 加 `/status` 分支:statusLines 结果以 `"  ;  "` 连接进 `state.notice`(单行提示)+ dirty 重绘;theme 取运行期 palette(plair→plain/default,比 env 准);planFeatures 传 true(TUI 无该开关) |

## 2. 决策要点

| # | 决策 | 理由 |
|---|---|---|
| D1 | notice 单行拼接 | UiState.notice 是单行一次性提示(L117);多行渲染需动 Layout,YAGNI |
| D2 | TUI planFeatures=true | Fullscreen 无 planFeatures 字段(grep 证实);TUI 权限模式由 gate.isPlanMode()/isBypassAll 直接反映 |
| D3 | 共享口径 | CLI 与 TUI 不再可能漂移出第二套 token/会话数字;StatusCommandTest.statusLinesSharedSingleSourceOfTruth 钉 5 行结构 |

## 3. 影响面

- printStatus 输出与 R251 版本逐行一致(printStatus 委托不改输出)。
- TUI /plan、/init 仍未接(记录性遗留,/init 属文件脚手架价值低)。
