# 45 · Markdown 代码块高亮学习(round 44 计划)

> 学习记录(2026-09-07)
> 目的:模型回复中的 ``` 围栏代码块与行内 `code` 用主题色渲染,提升阅读体验。
> 输入:Palette.java + Fullscreen/UiState/Layout 渲染管线审计。

---

## 1. 现状审计

| 组件 | 现状 | 缺口 |
|---|---|---|
| Palette | record(userColor, assistantColor, toolColor, dim);defaults()/plain()/fromEnv(JCC_THEME) | 无"代码"专用色,可复用 dim 或 toolColor |
| 渲染管线 | Fullscreen 持有 palette(L103);UiState 组装 → Layout.compose(w,h,state,plain,palette) 取色 | 模型回复文本直接拼进渲染,无 Markdown 解析 |
| 区块模式 | 非 tty 降级为区块 CLI(println 输出) | 同样无高亮 |

**核心缺口**:没有任何 Markdown 感知——```java 代码块与正文同色,行内 `code` 无区分。Claude Code 的核心体验之一是代码块突出显示。

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 独立纯函数 | 新建 `MarkdownHighlighter` 工具类:`highlight(String text, Palette)` → 带 ANSI 的文本;不依赖 TUI 状态,可单测 |
| D2 | 围栏识别 | ` ``` ` 开行 → 后续行用 `dim` 色渲染,直到下一个 ` ``` `;语言标签(` ```java `)吞掉不显示 |
| D3 | 行内 code | 反引号包裹片段 → `toolColor`(浅色)渲染;未闭合反引号原样保留 |
| D4 | 无色降级 | Palette.plain()(JCC_ANSI=0 / NO_COLOR)→ 原样返回,不插 ANSI |
| D5 | 接入位置 | 区块模式(Cli 输出路径)+ 全屏 TUI(渲染文本进入 UiState 前);本轮优先区块模式 + TUI 两者都接 |
| D6 | 测试 | 围栏块识别/语言标签吞掉/行内 code/未闭合原样/plain 无色/普通文本无侵入 |
