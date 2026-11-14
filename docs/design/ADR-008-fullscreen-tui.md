# ADR-008:全屏区块式 TUI(v0.4 SP2)—— 选型与架构

> 状态:已接受(规划) · 2026-09-06
> 关联需求:SRS FR-32 SP2(v0.4)
> 依据:notes/18(选型与接缝审计)、notes/16(区块设计)、JLine3/Lanterna 官方文档

## 背景

round 13 的"区块式 UI v0.1"是滚动式(逐块打印),v0.4 升级为**全屏 TUI**:
alt-screen 独占终端、消息列表可滚动、底部工具面板、实时状态栏、resize 自适应。

## 决策

1. **终端层用 JLine3**,渲染/布局自研":
   - JLine 负责最难且最易错的跨平台层:raw-mode 输入、终端尺寸+WINCH、键解析、
     Windows ANSI(JNI/FFM provider)、dumb 降级、非交互检测。
   - 版本:3.29(jdk8 classifier,兼容 JDK21);Windows 显式 provider("jni")。
   - 我们自研:内存行缓冲 + 差分刷新 + 布局纯函数(header/消息列表/工具面板/输入行),
     复用 round 13 的 Tui(SGR 常量/stripAnsi)与区块样式。
2. **渲染模型**:全量内存行缓冲,与终端现行逐行 diff,只刷新变化行;resize 全量重绘。
3. **线程模型**:**工作线程跑 AgentLoop,主线程渲染+读键**。
   - 现有 `ChatProvider.Listener.onTextDelta` / `ToolObserver` / `Session.add`
     就是现成的"事件出口"——TUI 把它们接到线程安全的状态队列,内核零改动(notes/18 §2)。
   - Ctrl+C:进 AgentLoop 的既有 InterruptedException 路径。

> **演进说明(2026-11-14,第 4 批文档轮)**:上面这条**已失效,照它写会回归 R548 P0**。
> 取消语义现由 `AgentLoop.cancelRequested`(volatile)承载,**不依赖线程中断标志**;
> R548 修过「中断标志残留导致 `FileChannel` 抛 `ClosedByInterruptException`、会话线程永久毒化」,
> 批次 2 报告 §4 / §3.2 又把「取消不依赖中断标志」列为确认健康的架构结论。
> 当前链路:ESC → `cancelCurrentTurn()` 置标志 → 三个相位各自检查 → 统一 `finishCancelledTurn`。
> **不要再按 `InterruptedException` 设计取消逻辑**。
4. **布局(SP2a)**:状态栏(模型/会话/token) + 消息列表(区块滚动) + 输入行;
   **SP2b**:底部工具面板(可折叠) + 完整键绑定(↑↓ 滚动 / PgUp PgDn / Ctrl+C / 输入行编辑);
   **SP2c**:斜杠命令提示、主题、与区块 CLI 等价。
5. **降级**(同 round 13):非 tty / JCC_ANSI=0 / NO_COLOR / 全屏初始化失败 → 回退区块 CLI,不崩。
6. **依赖豁免**:NFR-7 追加 jline 运行时依赖(全屏 TUI 专用);GraalVM 打包记
   `--enable-native-access=org.jline.terminal.jni`(或改 FFM provider,JDK22+)。

## 备选与理由
- Lanterna gui2:组件/widget 模型重,与"流式块渲染"理念不合;只借鉴其内存屏幕缓冲思路。
- 纯自研 ANSI+raw-mode:Windows 无标准 raw-mode API,跨平台成本不抵收益 → 淘汰。
- 重构 loop 为异步事件驱动:改动面大,且现有同步 loop 已被 14 轮验证;回调接缝足够 → 不重构。

## 后果
- 新增 1 个运行时依赖(jline);jar 体积 +~1MB;原生打包需追加 native-access 参数。
- Cli 交互路径改为"检测 tty → 全屏 TUI / 区块 CLI"双轨,共享 Session/loop/权限/MCP 全部能力。
- 验收仍以真机交互为准(手测),纯函数(布局/行缓冲 diff)进单测。