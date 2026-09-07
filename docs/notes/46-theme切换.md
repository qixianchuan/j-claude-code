# 46 · /theme 命令学习(round 45 计划)

> 学习记录(2026-09-07)
> 目的:实现会话内 /theme 切换(default/plain),兑现 Palette 注释里预留的设计意图。
> 输入:Fullscreen.java(L98-112、L196-207)+ Cli 区块模式取色路径审计。

---

## 1. 现状审计

| 组件 | 现状 | 结论 |
|---|---|---|
| Fullscreen.palette | `private Palette palette = Palette.fromEnv();`(L103,非 final 可变字段);注释已写"/theme 会话内切换" | **预留已就位**:字段可变,改值即生效 |
| 渲染链路 | 每次渲染 `Layout.compose(w, h, state, true, palette)`(L201-202)从字段取主题 | 改字段 → 下一帧即用新主题,无需重建 |
| 区块模式(Cli) | 只用 `boolean ansi` + Tui 常量(userHeader/assistantHeader/toolLine),不走 Palette | **/theme 只影响 TUI**(区块模式颜色来自硬编码 Tui 常量,本轮不改,符合"渲染层注入"设计) |
| Palette 工厂 | fromEnv():JCC_THEME=plain → plain();否则 defaults() | 切换实现可复用 fromEnv 逻辑 |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 命令形态 | 全屏 TUI 内输入 `/theme` 或 `/theme plain|default` 切换;无参=打印当前主题名;未知参数→提示用法 |
| D2 | 切换实现 | Fullscreen 加 `setTheme(String)`:plain/default(忽略大小写)→ palette 字段;未知→提示不切换 |
| D3 | 渲染即时生效 | 字段赋值在 worker 输入处理线程完成,下一次渲染循环自动取新主题(无需手动重绘) |
| D4 | 状态回显 | 切换后 state.notice 提示"已切换为 plain 主题";无参时提示当前主题 |
| D5 | 测试 | setTheme:plain→palette==plain();default→defaults();未知值不切换且不抛;输入 "/theme" 无参路径不崩 |
