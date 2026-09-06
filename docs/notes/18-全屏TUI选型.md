# 18 · 第十五轮学习:全屏 TUI 选型与架构(v0.4 SP2 规划)

> 学习记录(2026-09-06)
> 目的:规划 v0.4 全屏区块式 TUI(FR-32 SP2,替代 round 13 的滚动区块 CLI)。
> 输入来源:JLine3 官方文档(terminal/raw-mode/尺寸/WINCH/Windows ANSI)、
> Lanterna 三层架构文档、notes/16(区块设计)、当前 Cli/AgentLoop 接缝审计。

---

## 1. Java 全屏 TUI 三条路线

| 方案 | 提供 | 代价 | 结论 |
|---|---|---|---|
| **JLine3**(terminal 层) | raw-mode 输入、终端尺寸+resize(WINCH)、键解析(LineReader)、Windows ANSI(经 JNI/FFM provider)、dumb 降级 | +1 运行时依赖(jline 3.29 用 jdk8 classifier 兼容 JDK21);Win 用 JNI provider | **采用**: 最难且最容易做错的"终端层"交给出名的库  |
| Lanterna 全套 | 低层 terminal/屏幕缓冲/gui2 组件(windows/buttons) | 组件模型偏重,与"流式块渲染"理念不符 | 不用 widget 层;其"内存屏幕缓冲"思路参考 |
| 纯自研 ANSI | 零依赖 | Windows raw-mode 无标准 API(需 SetConsoleMode/JNI),跨平台坑最深 | 淘汰 |

**注**: 自研部分仍是**渲染与布局**(内存行缓冲+差分刷新+布局纯函数),保持"灵魂很小"。
依赖豁免: NFR-7 追加"jline(全屏 TUI 专用)"豁免;GraalVM 打包时其对 JNI/FFM 的 native-access 需求
记入 ADR-008(构建参数 --enable-native-access=org.jline.terminal.jni)。

## 2. 关键接缝洞察:我们的 loop 已经是"回调流出"架构

- `ChatProvider.stream(TurnRequest, Listener)` —— Listener.onTextDelta 逐字增量回调
- `ToolObserver.onToolStart/End/onCompaction` —— 工具生命周期回调
- `Session.add` —— 消息落盘即通知

**结论**: 全屏 TUI 不需要重构 AgentLoop 内核 —— 只需把这些回调接到"渲染状态队列/增量渲染器"。
这正是 Claude Code(事件驱动/异步)与我们的同步 loop 之间的桥。线程模型用"工作线程跑 loop,
主线程渲染+读键",回调线程安全地投递增量。

## 3. 渲染模型(借鉴 Lanterna 屏幕缓冲 + brick 布局)

- **内存行缓冲 ↔ 终端对应行 差分**: 每次状态变化只 diff 改动行,避免全屏闪
- **布局(纯函数)**: 顶部状态栏(模型/会话/token) + 消息列表(可滚动,区块 = 标题行+内容+分隔线,
  round 13 的 Tui 常量/函数直接复用) + 底部工具面板(auto-collapse 可折叠) + 输入行
- **光标/键**: JLine LineReader 或底层 Terminal.reads();↑↓ 滚动历史、PgUp/PgDn 翻页、
  Enter 提交、Ctrl+C 中断、/ 命令前缀透传、resize 事件重绘

## 4. 事件循环与线程(最难点,规划定策略)

```
主线程: while(running){ 读键→更新状态→重绘 }
工作线程: 提交输入→runOnce(流式回调投递增量到队列)
差分渲染器: 每帧消费状态快照,生成行缓冲,与上次 diff,刷新终端
```
- 输入行在后台流式输出期间保持可读(不阻塞)——JLine 非阻塞读取配合
- 中断: Ctrl+C → 设置中断标志 → AgentLoop 的 InterruptedException 路径(现有!)

## 5. 分阶段(SP2 拆解,便于真机验证)

| 子项 | 内容 | 验收 |
|---|---|---|
| SP2a | 全屏框架:alt-screen(?1049) + header + 消息列表 + 输入行 + resize + 基础滚动 | 会话可全屏浏览对话并输入 |
| SP2b | 工具面板(折叠) + 完整键绑定(↑↓/PgUp/PgDn/Ctrl+C) + 状态栏(token/模型) | SPI 全功能交互 |
| SP2c | 打磨:/命令提示、历史、主题、降级一致性 | 与区块 CLI 同体验等价 |

## 6. 降级矩阵(与 round 13 一致)

| 条件 | 行为 |
|---|---|
| 非 tty(管道/headless) | 现区块 CLI / headless 输出,不启动全屏 |
| JCC_ANSI=0 / NO_COLOR | 现区块 CLI(纯文本) |
| 全屏初始化失败 | 捕获 → 回退区块 CLI,不崩 |