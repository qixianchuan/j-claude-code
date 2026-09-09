# 191 · 迭代:formatDuration 接入 ToolObserver(round 248)

> 迭代轮(2026-09-09)
> 依据:notes/190(D1/D2 接缝设计)。G17 闭环第一步:格式化方法获得调用点。

---

## 1. 代码变更

| 文件 | 变更 |
|---|---|
| `ToolObserver` | 新增 **default** `onToolEndDuration(toolName, toolUseId, success, resultPreview, durationText)`——空实现,已有观察者(含 noop)零改动可编译(notes/190 D1) |
| `AgentLoop` invoke 成功路径 | `onToolEnd` 之后补调 `onToolEndDuration(..., formatDuration(System.nanoTime() - t0))`——复用 invoke 的 t0,文本现算无共享状态(notes/190 D2) |

## 2. 契约要点

| # | 要点 |
|---|---|
| D1 | preflight 拒绝路径(未注册/deny/用户拒绝)**不调**耗时回调——非执行耗时,标了误导 |
| D2 | 失败路径(异常)**暂不调**——官方惯例失败行原因优先;记 R249 验证后决定是否补 |
| D3 | 并发安全:durationText 在回调线程内现算,onToolEndDuration 与 onToolEnd 同线程同批,实现方线程安全要求不变 |
| D4 | 显示侧(CLI/TUI 消费 durationText 画 `· 2.3s` 后缀)在 R249 验证轮一并评估;本轮先落数据通路 |

## 3. 影响面

- ToolObserver 二进制兼容(default 方法);Tui/Cli 现有实现无需改动。
- lastToolDurationMs 字段保留(notes/54 既有契约),耗时回调是外传补充而非替代。
