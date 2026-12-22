# OPEN-ITEMS —— 当前挂账单一来源

> **同步于** 2026-12-22 批次 66（用量账本复核补强），审查基线 `abdc9c7`。
> **权威口径**：本文件是**当前还有哪些没解决**的唯一来源。各审查报告正文的「未修 / 待定 / 挂账」是**当时快照**，一律不作当前态使用；报告只引用本文件，不重述状态。
> **维护纪律**：每批修完，只改本文件 + 在对应报告头部留一行校准说明；**旧报告正文原样保留不删**。
> **校准头部「同步于第 N 批」时，必须同步核对 §0 基线的测试数/轮次** —— 第 5、6 批都只改了
> 挂账状态或头部，把 §0 留在第 4 批的 2560，造成「头部写第 6 批、正文写第 4 批数字」自相矛盾
> （批次 7 报告 §3.2 定位到失守点；第 7 批 2593 → **第 8 批 2617 → 专家复核 2622 → 2026-11-27 回查 2624 → 第 9 批 2632 → 第 10 批 2634 → 第 11 批 2643 → 第 12 批 2649 → 第 13 批 2654 → 第 14 批 2670 → 第 15 批 2676 → 第 16 批 2679 → 第 17 批 2680 → 第 18 批 2683 → 第 19 批 2684 → 第 20 批 2687 → 第 21 批 2696 → 第 22 批 2704 → 第 23 批 2704 → 第 24 批 2709 → 第 25 批 2710 → 第 26 批 2713 → 第 27 批 2718 → 第 28 批 2735 → 第 29 批 2751 → 第 30 批 2762 → 第 31 批 2767 → 第 32 批 2772 → 第 33 批 2789 → 第 34 批 2793 → 第 35 批 2800 → 第 36 批 2816 → 第 37 批 2823 → 第 38 批 2830 → 第 39 批 2840 → 第 40 批 2846 → 第 41 批 2848 → 第 42 批 2848（0.9.0 发布，无新增测试） → 第 43 批 2855 → 第 44 批 2861 → 第 45 批 2865 → 第 46 批 2866 → 第 47 批 2867 → 第 48 批 2868 → 第 49 批 2869 → 第 50 批 2870 → 第 51 批 2871 → 第 52 批 2873 → 第 53 批 2874（第 54~61 批维持 2874）→ 第 62 批 2875 → 第 63 批维持 2875 → 第 64 批 2893 → 第 65 批 2902 → 第 66 批 2907**）。
> **为什么需要它**：前 3 批反复踩同一个坑 —— 报告标"未修"的项后来修好了（批次 1 一次性抓到 4 项），照旧报告去"修"轻则白干、重则改坏正确实现（见 `代码审查报告-2026-11-07.md` §6.2 记录的失败模式）。

---

## 0. 当前基线（可核对）

| 指标 | 值 |
|---|---|
| 版本 | 0.9.0 |
| 轮次 | R548 + 分期分批 Code Review 第 1~25 批 + 专家复核 + 发布后改进第 26 批 + 第 27 批（斜杠命令路由单一来源）+ 第 28 批（测试覆盖补强）+ 第 29 批（定向变异测试补强）+ 第 30 批（CancellableHttp 直测补齐）+ 第 31 批（OAuth/MCP 资源测试洼地补齐）+ 第 32 批（Providers 环境解析接缝）+ 第 33 批（WebFetch 契约与边界补测）+ 第 34 批（MCP 适配层补测）+ 第 35 批（TUI 状态行与按键边界补测）+ 第 36 批（Glob/Read 契约与边界补测）+ 第 37 批（Doctor 自检契约与边界补测）+ 第 38 批（BashTool 契约与流捕获边界补测）+ 第 39 批（ChangeDiff 契约与边界补测）+ 第 40 批（OAuthFlow 契约与边界补测）+ 第 41 批（文档分层治理与索引）+ 第 42 批（0.9.0 版本发布）+ 第 43 批（斜杠命令输出槽与共享 handler）+ 第 44 批（斜杠命令共享 handler 扩展）+ 第 45 批（斜杠命令共享 handler 续并）+ 第 46 批（/diff 共享 handler 与 /tasks 参数边界）+ 第 47 批（主题与模型列表共享 handler）+ 第 48 批（版本回退单一来源修复）+ 第 49 批（/doctor 共享 handler）+ 第 50 批（/plan 共享 handler）+ 第 51 批（/model 解析与文案共享）+ 第 52 批（/goal 校验器与控制分类收口）+ 第 53 批（/help 索引生成收口）+ 第 54 批（帮助文本外移）+ 第 55 批（serve 装配外移）+ 第 56 批（CliResume 会话装配外移与 EOL 校准）+ 第 57 批（CliReports 报告纯函数外移与文件数校准）+ 第 58 批（trust/sessions/cleanup 纯函数并入 CliReports）+ 第 59 批（status/theme/mode/history 辅助并入 CliReports）+ 第 60 批（MIT LICENSE 与 Gitee Go 流水线改写）+ 第 61 批（PIT 分片入口与 session 包实测）+ 第 62 批（提示词内容信任边界声明）+ 第 63 批（切换 Apache-2.0 许可）+ 第 64 批（合入用量持久化账本）+ 第 65 批（用量账本复核修正）+ 第 66 批（复核补强） |
| 测试 | **2907 例**（2903 通过 / 4 跳过）· JaCoCo 门禁通过（指令覆盖率 89.4%，pre-push 摘要；本地 CSV 45651/51022≈89.47%） |
| 笔记 | 430 篇（编号 00~450） |
| 主源码 | 122 个 Java 文件 |
| 工具链 | JDK `D:/software/jdk-21.0.2` · Maven `C:/tools/apache-maven-3.9.9`（旧 `F:/environment/*` 已失效） |

---

## 1. 历史定级复核：两条边界项（**已由 P0/P1 下调为 P2/P3**）

> R548 修复了历史 P0，即工具取消后残留中断标志导致后续会话写入失败。`AgentLoopToolPhaseCancelTest.escDuringUninterruptibleSerialToolStillPersistsAndDoesNotPoisonNextTurn` 覆盖该回归。下表记录 2026-11-15 对另外两项故障的单独定级，2026-11-27 复核补充了各自的等待边界。
>
> | 项 | 实际触发面 | 现有兜底 | 原定 | **复核后** |
> |---|---|---|---|---|
> | 8.4 | Windows + 父进程先死 + 孙进程 reparent 的**异常拓扑**下，退出路径 `close()` 挂起；不涉数据损坏/安全绕过 | `close()` 内已有 `ProcessTree.killTree` + `waitFor(3s)` + `descendants().destroyForcibly()` 可处理父进程仍存活的常规退出。父进程先退出且后代仍持有管道时，最终关闭流可能一直等待 | P0 | **P2 → 已按 §3.3 决策② 收口（第 18 批）** |
> | provider 取消盲区 | 等响应头/帧间空隙时 ESC 响应延迟；批次 2 已修「ESC 被完全忽略」的放大器 | 默认配置：`IdleGuard` 空闲超时 **120s**，响应头超时 **600s**（第 8 批已校正批次 3B 的 2701~2749ms 是探针值、非生产默认） | P1 | **P3 → 已修（第 11 批）** |
>
> 8.4 已按 §3.3 决策② 收口（第 18 批，2026-12-16）：书面接受该异常拓扑 ~90% 捕获率，并把 `StdioTransport.close()` 末尾的 `reader.close()` 改为虚拟线程有界关闭（`READER_CLOSE_TIMEOUT_MS = 2000ms`，超时放弃等待，幂等）；真实两跳逃逸拓扑下旧写法实测挂 12048ms，恢复后有界返回（`StdioTransportCloseBoundedTest` 3 例）。Provider 取消盲区已由第 11 批收口（上表「120 秒空闲超时 / 600 秒响应头超时」是修复前的兜底口径，保留为历史记录）。下方保留实测记录、决策过程与残余限制。

### 1.1 【已按 §3.3 决策② 收口（第 18 批）；P2，原误标 P0】8.4 根治：`ProcessTree.killTree` 对 reparent 孤儿孙进程无效

> **第 18 批收口（决策②）**：`StdioTransport.close()` 末尾 `reader.close()` 改 `closeReaderBounded(reader, READER_CLOSE_TIMEOUT_MS=2000)`（虚拟线程 + `join(timeout)`，超时返回 false 放弃等待；`readerCloseStarted` 幂等）；`close()` 总上界 ≈ taskkill 5s + waitFor 3s + reader 2s ≈ 10s。新增 `StdioTransportCloseBoundedTest` 3 例：假阻塞 reader 直测有界语义；真实两跳拓扑（launcher → Intermediate → powershell Start-Sleep 12，launcher/中继退出后 `p.descendants()=[]`，调用方阻塞在 `receiveLine`）断言 `close()` < 5s 返回；变异回直接 `reader.close()` 实测 12048ms 红 → 恢复后 ~2.5s 绿。**残余（书面接受）**：两跳逃逸形态（~1/10）孤儿孙进程可能存活到自然结束；超时后后台虚拟线程/读线程等到孙进程退出才真正收尾（daemon 不阻 JVM 退出）；Job Object / `CREATE_SUSPENDED` 根治未做；jna scope / ADR-006 语义未动。详见 [第 18 批报告](code-review-2026-12-16-批次18-8.4close有界超时兜底.md)。
>
> 下方为第 3 批（修复前）的实测记录与三样前置条件，保留不删。

- **现象**：父进程先死后 `taskkill /T /F` exit=128「没有找到进程」，孤儿孙仍持 stdout 管道写端 → Windows `CloseHandle` 等阻塞中的 `ReadFile` → `StdioTransport.close()` 挂死（实测 4508ms）。
- **唯一内核级根治**：Windows **Job Object**（`TerminateJobObject` / `KILL_ON_JOB_CLOSE`）。批次 3A 已实测：**机制确实有效**（父死、孙 reparent 后 `gcInJob=true`，Terminate 后孙 0ms 死），且绑定只靠 `OpenProcess`+`AssignProcessToJobObject`、**管道捕获方式不用改**。
- **三样前置条件未齐，故挂账**：
  1. `jna` 是 `runtime` scope —— 实测 `import com.sun.jna.Library` 进 `src/main` 直接 compile BUILD FAILURE。需**扩权 `pom.xml`**（改 compile 或引 `jna-platform`）+ 补 native profile 的 JNA 反射配置。
  2. **Job 句柄生命周期归属**：`ProcessTree` 现在是无状态静态工具、被 4 处调用；收进去要改 API（新增 `bindJob`/`disposeJob`），或只在 `StdioTransport` 内嵌（会形成平行实现，需书面豁免）。还要定**绑定失败时的降级口径**。
  3. **生产形态只有 9/10 捕获**（批次 3A X-4，1 轮孙逃逸）。要 100% 需 `CREATE_SUSPENDED` + `CreateProcessW` 自建管道（`ProcessBuilder` 不支持，且要重新验证 ADR-006 stderr 继承、`McpProcessEnv` 环境净化、`native.encoding` 三条语义）；或**书面接受 90% 并加 close 有界超时兜底**。
- **测试纪律（必须写进立项书）**：**不得**用信号文件/marker 把"孙在 Assign 之后创建"做成人工理想时序——那测的是 X-2 而非生产形态 X-4，绿得漂亮却覆盖不到 1/10 逃逸。测试要能在父已死、孙 reparent 后确定性地观测"close 有界返回 + 孙进程归零"。
- **证据**：`docs/code-review-2026-11-14-批次3-协议数据面与根治可行性.md` §1（含 X/Y/Z 三方案全部实测数据）。

### 1.2 【已修 · 第 11 批（2026-12-16）】provider 相位 ESC 取消盲区（原 P3，原误标 P1）

> **第 11 批收口**：三窗口一次收齐 —— (a) 等响应头：`net/CancellableHttp.sendAwaitingCancel`（`sendAsync` + 50ms 轮询取消 + 取消与响应头竞态时用 `whenComplete` 关掉迟到响应体）；(b) 首字节未到 / (c) 帧间空隙：`IdleGuard.wrap(in, idle, cancelCheck)` 取消感知变体从外部关流，provider 用 `wasCancelledClosed` 翻译为 `CancellationException`（`idle<=0` 只关空闲超时、不关取消）。保持「取消不依赖中断标志」红线（测试断言 worker `isInterrupted()==false`）。真实 `HttpServer` + 真实 `HttpClient`，两个 provider × 三窗口 `ProviderCancelWindowTest` 6 例**先红后绿**（旧实现 6/6 红）；`IdleGuardTest` +3 例。详见 [第 11 批报告](code-review-2026-12-16-批次11-provider取消盲区三窗口收口.md)。
>
> 下方为第 3 批（修复前）的实测记录与三方案评估，保留不删。

- **现象**：`http.send()` 等响应头（默认 10 分钟）、帧间 `readLine()` 阻塞（2 分钟）期间按 ESC 完全无效（实测 ESC 后 2701~2749ms；健康对照 66ms）。
  - **第 8 批口径校正**：上述 2701~2749ms 是批次 3B **把 idle 调小后的探针值**，不是生产默认；当前默认配置是 120s（帧间空闲）和 600s（等响应头）。第 8 批 B 路复核后建议**继续挂账**：`IdleGuard.wrap` 在 `http.send()` 之后，(a) 等响应头阶段物理上没有流可关，只扩展 IdleGuard 只能修 (b)(c)，属于批次 3 明令禁止的「部分修复」。
- **批次 2 已修掉放大器**：`AgentLoop` 的 `catch(IOException)` / 成功路径补 `cancelRequested` 判定、`runOnce(listener=null)` 断链。**剩的是"阻塞等待期间的空窗"**。
- **三方案全部挂账**（批次 3B 实测）：
  - `sendAsync` + `cf.cancel`：CF 在**响应头到达即 complete**，而真实 SSE 一定先发响应头再逐帧写 → (b) 首字节未到 **2540ms 无效**、(c) 帧间空隙 **2514ms 无效**；只修了 (a) 等响应头（322ms 有效）。**部分修复把"已修"假象钉死比不修更糟**。
  - `interrupt` provider 相位：实测**直接回归 R548 P0**（`ClosedByInterruptException`），且等响应头阶段抛的 `InterruptedException` 在 `AgentLoop` 里无人接。
  - 全面响应式消费：远超"≤2 文件、不动契约"约束，还要动 `net/IdleGuard`、打破 `same-thread=true` 假设。
- **有效线索**：批次 3B E6「从外部 `close(response.body())`」307ms、中断标志干净 —— 正是 `IdleGuard` 的现成机制。下一批可评估把"超时关流"扩展成"取消时关流"，但需先**放开 `net/` 文件所有权**，并处理 (a)(b)(c) **两套机制叠加**的生命周期。
- **测试纪律**：必须补 (b)(c) 两类真实 `HttpServer` + 真实 `HttpClient` 的零帧/帧间用例，**不能用立即检查 `isCancelled()` 的假 provider**（那恰好只覆盖"有帧"路径）。全程保持"取消不依赖中断标志"。
- **证据**：批次 3 报告 §2。

---

## 2. 待修项（技术，按优先级）

> **第 5 批收口**：`2.2 / 2.5 / 2.9 / 2.10 / 2.11 / 2.12` 已修（见
> [批次 5 报告](code-review-2026-11-15-批次5-挂账清零与纪律固化.md)），状态列已标 ✅；
> 其中 `2.9/2.10` 的根治靠新增的 `EnvVarDocDisciplineTest`，`2.12` 靠 `ToolDocDisciplineTest`。
> **第 6 批**：`2.7`（Hooks 外层注入）已修，子代理不再重复触发 SessionStart / 重复读配置；
> 未 100% 收敛的边界见 `2.13` 与 [第 6 批报告](code-review-2026-11-15-批次6-Hooks外层注入.md) §6。

| # | 项 | 状态 | 前置/阻塞 | 出处 |
|---|---|---|---|---|
| 2.1 | 有界读取统一出口 / `split` 二次复制 / 裸 `ofString` | ✅ **已收口(第8批)** | 新增 `net/BoundedReads` 作为**唯一字节级原语**（`max+1` 探测 + long 域钳位），`BoundedBodyHandlers.readBounded` 委托之；5 处平行实现（2×`readLimited` / `readLimitedText` / `readCapped` / `readBounded`）全部删除、各自只保留语义层；`sseBody.split(...,-1)` 改 `BufferedReader` 逐行迭代（14 组边界探针等价）；`ModelDiscovery` + `OAuthFlow`×2 三处裸 `ofString` 换装有界出口；`BoundedReadsDisciplineTest` 零豁免扫描防第 7 份复发。**口径更正**：批次 7 附录 B 说的「`readBounded` 生产零调用」不成立 —— 它经 `ofString` 的 mapper 被 `rawPost`/`terminateSession` 调用；真正的问题是「语义不统一」而非「没人用」。**专家复核补注**：「静默截断」两处出口`readDiagnostic`/`readStringAndClose` 必须走 `readPrefix`（不探测第 N+1 字节），见 §2.17 | 批次 1 §2.1 / 批次 3 §3.1 / 批次 7 附录 B / **第 8 批报告 §2 / 专家复核报告 §2.1** |
| 2.2 | `Timeouts` idle/stdio 超大值（`Long.MAX_VALUE`）无上限 → 看门狗永不触发 | ✅ 已修(第5批) | 加合理上限或让 `Guarded` 在 EOF 自行置 `closed`；后者需连 `wasIdleClosed()` 语义一起回归 | 批次 2 §1.3 F3 |
| 2.3 | `AgentLoop`（原 `:503`，当前 `:572` 已漂移）无条件 `cancelRequested=false` 吞掉 turn 边界到达的取消 | ✅ 已修(第8批) | 清零从 `while` 循环体内移到 `runOnce` 入口，一次用户消息只清一次；6 层补偿逻辑与两条红线测试（`TurnCancelTest` / `FullscreenLifecycleTest`）原样保留。用 `AgentLoopTurnBoundaryCancelDisciplineTest` 零豁免结构断言钉住（微秒窗口不做概率性压测）。**根因表述更正**：清零位于 while 内、每工具轮一次，窗口是 `:753 检查 → 下一轮 :572` | 批次 2 发现 6 / **第 8 批报告 §3** |
| 2.4 | 并行批 `Future.get()` 无独立超时、`shutdownBounded` 在 `finally` 保护不到 `.get()` 挂住 | ✅ 已决策不做（第 23 批，P3 取舍） | **决策依据**：工具自身已有超时（Bash/HTTP/MCP 等），ESC 取消会中断工具相位线程打断 `Future.get()`（`InterruptedException` 分支跳出，`finally` 执行 `shutdownNow`，已有取消回归覆盖）；并行批含 `Task`/`Bash` 合法长任务，强设统一等待上限会误杀正常任务。注释已在 `AgentLoop.executeBatchInner` 的 `futures.get(k).get()` 前标明决策 | 批次 2 发现 7 / 第 23 批 §1.1 |
| 2.5 | `SseFrameParser` 不剥离行尾 `\r` | ✅ 已修(第5批) | **生产两条喂行路径都先吃掉 `\r`，当前不可达**；补齐后需同步更新 `SseFrameParserTest` 的现状断言 | 批次 2 §4 取舍 #8 |
| 2.6 | `OAuthFlow` / `ProxySettings` 的系统属性组合、`pollPush` 阻塞等待 | ✅ 已收口（第 19 批：`ProxySettings` 按 §3.2 决策② 修；第 23 批：`pollPush` 阻塞等待决策不做） | `ProxySettings` 未配置 scheme 回落 JVM 默认选择器已按 §3.2 决策② 落地（回环/NO_PROXY 先判；`ProxySettingsTest` 假默认选择器 2 例先红后绿，测试 2683→2684）。`pollPush` 阻塞等待不提供：唯一消费者 `McpClient.drainPush()` 只在 `callTool`/`readResource`/`getPrompt` 三个同步 RPC 入口前轮询，无独立消费线程，阻塞 API 无调用方且会引入无界等待面（第 8 批已有 256 消费预算与先红后绿回归）；`HttpTransport.pollPush()` Javadoc 已标明第 23 批决策。`OAuthFlow` 两处**响应体无上限**已在第 8 批并入 §2.1 收口、**无界 `HttpClient`** 早已修（`HttpHolder` 共享实例），旧报告口径过期别再重复查 | 批次 1 §2.1 / **第 8 批报告 §4** / **第 19 批** / 第 23 批 §1.2 |
| 2.7 | `Hooks` 改外层注入（A 批 P2-8） | ✅ 已修(第6批) | 已消除:子代理复用外层实例、跳过 fire;剩余边界见 `2.13` | 四批独立复核 §6 |
| 2.8 | 输出槽抽象 / 命令分派单一来源 | 🟡 输出槽/共享 handler 已覆盖 26 条命令（第 27 批路由单一来源；第 43 批 6 条；第 44 批 10 条；第 45 批 3 条；第 46 批 1 条 /diff；第 47 批 /theme + /models 格式化；第 49 批 /doctor；第 50 批 /plan；第 51 批 /model 解析与文案）；第 52 批 /goal 校验器与控制分类收口至 `GoalRunner`；第 53 批 TUI `/help` 索引生成收口至 `SlashHandlers.helpIndex`；第 54 批启动 `Cli` 拆分（帮助文本外移到 `CliHelp`，`Cli.help` 保留委托）、第 55 批把 `--serve` 装配外移到 `ServeMode`、第 56 批把 `--resume` 会话装配外移到 `CliResume`、第 57 批把 doctor/`/mcp`/`/audit`/`/usage`/解析兜底外移到 `CliReports`、第 58 批把 `/trust-hooks`/`/trust-mcp`/`/sessions`/`/cleanup`/会话搜索并入 `CliReports`、第 59 批把 history/theme/mode/status 辅助并入 `CliReports`（全量 2874 例、覆盖率 89.3%）；第 64 批 `/usage` 扩展 `--detail [all]`/`--rebuild` 子命令并接入 `SlashHandlers.usage` 双槽（REPL 多行 / TUI 单行，旧 `usage(tracker)` 保留兼容），第 65 批复核修正账本时序/会话隔离/未知值与 `/clear` 文案；`Cli` 剩余交互主循环与装配代码保留后续 | **第 27 批**：`SlashCommands.Entry` 增加 `Args`（NONE/ANY/CONFIRM_ONLY），新增 `SlashCommands.parse(String)` 返回规范化 `Invocation(主名, 参数)`；TUI 删除 `Fullscreen.slashCommands()` 28 项匹配表改 `dispatchSlash` switch，REPL 统一从 parse 取 `cmd` 后按主名分支；`/quit`→`/exit`、`/trust-* confirm` 严格边界、`/models <arg>` 中继保持原语义。新增 `SlashCommandsTest` 5 例；`SlashCommandParityTest` 改为校验两侧主名分派覆盖 + 别名归一（2 例）→ 全量 2718 例。**第 43 批**：新增 `SlashOutput`（full/notice 双槽）与 `SlashHandlers`，迁移 `/tasks`、`/sessions`、`/cleanup`、`/export`、`/audit`、`/mcp` 6 条命令（REPL 取 full，TUI 取 notice）；新增 `SlashOutputTest` 7 例 → 全量 2855 例、指令覆盖率 88.6%。**第 44 批**：继续合并 `/history`、`/usage`、`/mode`、`/todo`、`/effort`、`/trust-hooks`、`/trust-mcp`、`/restore`、`/clear`、`/rewind` 10 条命令的参数解析/副作用/双槽文案；`SlashOutputTest` 扩至 13 例 → 全量 2861 例、指令覆盖率 89.0%。**第 45 批**：继续迁移 `/compact`、`/status`、`/init`（压缩成功/失败/中断、状态页+goal 行与脚手架输出统一双槽）；`SlashOutputTest` 扩至 16 例并新增 `SlashHandlersCompactTest` → 全量 2865 例、指令覆盖率 89.1%。**第 46 批**：迁移 `/diff` 到共享 handler（TUI 模式不计算丢弃的全文，异常统一包装），并收紧 `/tasks kill` 词法边界（`/tasks killer` 仍走列表）；`SlashOutputTest` 扩至 17 例 → 全量 2866 例、指令覆盖率 89.1%（本地 CSV 89.2%）。**第 47 批**：`/theme` 解析/持久化/双端文案合并为 `SlashHandlers.theme`（返回主题名供 TUI 切换调色板）；`/models` 清单格式化合并为 `SlashHandlers.models`；`SlashOutputTest` 扩至 18 例 → 全量 2867 例、指令覆盖率 89.3%（本地 CSV）。**剩余**：其余状态/异步命令 handler 合并（`/model`/`/doctor net`/`/goal` 等）与 `Cli` 拆分仍保留为后续结构项 | 四批独立复核 / 4A §二 / 第 23 批 §1.3 / 第 27 批改进记录 / 第 43/44/45/46/47 批改进记录 |
| 2.9 | `docs/notes/41-env清单.md` 自称"完整清单"但只有 12 个变量（现 40+） | ✅ 已修(第5批) | 更新为与源码同步的权威清单，或撤下"完整"字样改为历史快照；让 `README`/`USAGE`/`.env.example` 统一指向它 | 4A D3-4 |
| 2.10 | README/USAGE 环境变量表缺 `JCC_HTTP_TOKEN` 等 13 个已读变量 | ✅ 已修(第5批) | 与 2.9 一并做（单一来源）；`EnvVarDocDisciplineTest` 可根治反复过期 | 4A D3-2 |
| 2.11 | `Main.java` 退出码 Javadoc 漏 4 / 5 | ✅ 已修(第5批) | 补 `4`=预算超限、`5`=`--json-schema` 不合规 | 4A D4-4 |
| 2.12 | `/goal resume` 口径、`Goal`→`goal` 命名（USAGE）、USAGE 重复 `ANTHROPIC_MODEL` 行 | ✅ 已修(第5批) | README 侧已在第 4 批修正；USAGE 待同步 | 4A D1-5 / D2-1 / D3-3 |
| 2.13 | **第 6 批遗留**：`/model` 重建重复触发 SessionStart、两端 `onUserPromptSubmit` 各自 `Hooks.load`、每会话配置读取 2 次 | ✅ 已修(第7批)，**有已知边界** | 顶层装配（方案 B）+ 实例级 CAS 幂等，生产链实测 `loadCount=1`（批次 7 附录 A）。**边界**：旧 public 签名仍可达、误用即退回 2 次；收敛靠约定而非架构断言；TUI 端已补 `FullscreenModelSwitchTest` 2 例但 `/model` 经 `hModel` 反射驱动，未走完整事件循环。**本批另修**：`WARNED_MATCHERS` 并发告警竞态（`computeIfAbsent` 原子化，32 线程实测从 20 次降到 1 次） | 第 6 批报告 §6 / **批次 7 附录 A** |
| 2.14 | `HttpTransport.flushGetStreamTail()` 在「队列满 + close()」时 `pushQueue.put()` 永久阻塞 | ✅ 已修(第8批) | 收尾路径不得再无限阻塞：改用 `offer(data, 250ms)`，队列有空位时尾帧照常入队，满则短等后丢弃、保证 finally 的 `getStreamUnavailable/getIn/in.close()` 一定落地。既有两条测试分别是零推送 / 1 条哨兵，都没构造满队列组合 | **第 8 批报告 §4**（C 路候选 2，先红后绿 TimeoutException） |
| 2.15 | `McpClient.drainPush()` 的 `while` 无消费上限，推送洪泛会饿死三个同步 RPC 入口 | ✅ 已修(第8批) | 单次消费加 256 预算（与推送队列容量同量级），剩余留给下一次 RPC 入口；不改 notes/42 D1 轮询模型、不引入阻塞等待 | **第 8 批报告 §4**（C 路候选 4，先红后绿 TimeoutException） |
| 2.16 | `McpClient.drainPush()` 的工具清单变更回调异常中止后续 RPC | 已修（2026-11-27） | 清单刷新后隔离观察者的 `RuntimeException`，保留新清单并继续工具调用。`McpDynamicToolsTest.notificationCallbackFailureDoesNotInterruptToolCall` 验证两项行为 | 第 8 批报告 §6 |
| 2.17 | `BoundedReads.readDiagnostic` / `readStringAndClose` 被统一到 `readAtMost` 后**多读了第 N+1 个探测字节** | ✅ 已修(专家复核) | 这两处只承诺「前 N 字节可用」，不关心是否超限；流恰好发满 N 字节却不 EOF 时会为探测字节一直等到连接超时（`HttpRequest.timeout()` 不保护 body 阶段）。新增 `readPrefix` 只读前 N 字节、不判 capped；`readAtMost` 保持不变以守住「超限即抛 / 413 / 截断提示」三条语义 | **专家复核报告 §2.1**（先红后绿 `IllegalStateException: 探测了第 N+1 字节`） |
| 2.18 | MCP POST 响应体读取缺少空闲保护 | 已修（2026-11-27） | `rawPost` 先取响应头，再按字节上限读取响应流并复用 `IdleGuard`。配置为 0 时关闭空闲检测。`HttpTransportBoundedResponseTest` 覆盖超时、字节超限与正常 JSON/SSE 回包 | 第 7 批交接复核附录 B |
| 2.19 | Windows 进程树清理忽略 `taskkill` 的失败结果 | 已修（2026-11-27） | 仅在辅助进程正常退出且退出码为 0 时视为成功，失败时使用 Java 进程句柄清理。已退出父进程下的孤儿仍受 §1.1 限制。批次 9 新增 `ProcessTreeTest` 3 例直测两个公共入口的成功路径与已退出容忍；**第 10 批**为 `ProcessTree` 增加两个包内可注入重载（`windows` 标志 + `LongPredicate taskkill`），`ProcessTreeTest` 补 2 例注入 `taskkill=false` 断言回退清理父进程与后代进程（旧口径模拟 `Tests run: 5, Failures: 2`，恢复后 5/5 绿）——回退分支已有决定论回归锚点。纯孤儿仍受 §1.1 限制 | 本轮静态复核 / 第 9 批 §1.1 / 第 10 批 §2 |
| 2.20 | MCP 旧版端点同源校验把缺失主机名视为相等 | 已加固（2026-11-27） | 同源比较前要求两侧均有有效主机名，继续按协议、主机和有效端口比较。`LegacyEndpointOriginTest.missingHostnameOnBothSidesIsRejected` 先红后绿钉住（旧口径 `Tests run: 7, Failures: 1`） | 本轮静态复核 / 第 9 批 §3 |
| 2.21 | provider 的 `>=300` 错误响应体读取缺空闲/取消保护（裸 `readDiagnostic(errIn, 800)` 在服务端发半截错误体后挂住时无限阻塞，ESC 也无效） | ✅ 已修（第 12 批） | 错误分支先 `IdleGuard.wrap(response.body(), errIdle, cancelCheck)` 再 `readDiagnostic`：取消 → `CancellationException(\"用户取消了本轮\")`；空闲超时 → `HttpStatusException(500)` 且 body 带「读取错误响应体超时:超过 N ms 未收到新数据」；完整错误体与按状态码的重试判定不变。`ProviderErrorBodyGuardTest` 6 例先红后绿（旧实现 4 失败 / 2 对照通过） | 第 12 批 §0 / §1 / §2 |
| 2.22 | 剩余 4 处 `http.send(..., BoundedBodyHandlers.ofString())` 生产调用点（`ModelDiscovery` / `OAuthFlow`×2 / `HttpTransport.close()` 的 DELETE）只有字节上限、没有响应体时间界（`HttpRequest.timeout` 只保护到响应头，对端发完头后停住不发完 body 即无限阻塞 / `close()` 被吊住） | ✅ 已修（第 13 批） | 新增 `BoundedBodyHandlers.sendAndRead(HttpClient, HttpRequest, long)`（`ofInputStream()` + `readStringWithIdleTimeout`，返回记录 `BoundedResponse(statusCode, headers, body)`）；`ModelDiscovery` / `OAuthFlow`×2 接入，空闲看门狗取 `min(全局 idle, 自身头超时 8s/30s)`，全局 `idle<=0` 时不做空闲检测；`HttpTransport.close()` 的 DELETE 改 `ofInputStream()` 拿响应头后立即关流；`BoundedBodyHandlers.ofString()` 保留为公开工具但生产零调用，`BoundedReadsDisciplineTest` 新增零豁免规则禁止生产再用并切换自检目标。新增/扩充 5 例（`ModelDiscoveryTest`+1、`OAuthIntegrationTest`+2、`HttpTransportCloseDeleteTest` 新 1、`BoundedReadsDisciplineTest`+1，旧实现 6 失败 → 恢复后全绿） | 第 12 批报告「已知限制」/ 第 13 批 §0 / §1 / §2 |
| 2.23 | 其余三处子进程输出抽干点（`TestsPassValidator` / `Hooks.drain` / `Cli.runGit`）仍按字节块各自 `new String(buf, 0, n, charset)` 独立解码（多字节字符跨块劈成 U+FFFD，R520 只在 `BashTool` 修过）且输出无上限累积（`TestsPassValidator` 注释声称「有界读取(最终只保留尾部)」但实为无界 `StringBuilder`；`Hooks` stdout 还会拼进用户输入） | ✅ 已修（第 14 批） | 新增 `tool/ProcessOutputDrain`（`Head` 头部封顶 + `truncated()` / `Tail` 环形尾部缓冲；两者均 `InputStreamReader` 增量解码、负责关流）；`TestsPassValidator` 改 `Tail(16_384)`（尾部 500 字符契约逐字不变）、`Hooks` 改 `Head(30_000)` 并超限附截断提示、`Cli.runGit` 改 `Head(16_384)`；新增 `ProcessOutputDrainTest` 10 例 + `HooksOutputBoundTest` 2 例 + `TestsPassValidatorTailTest` 2 例 + `ProcessOutputDisciplineTest` 2 例（零豁免禁止 `new String(buf,` + 自检三处接线；旧实现 42 例中 3 失败 → 恢复后 51/51 绿） | 第 14 批 §0 / §1 / §2 |
| 2.24 | `cli/InputHistory`（`~/.jcc/history`）：永不轮转（09-13 报告 2.37 / 11-01 复审 §5.5 / R547 计划，此前漏记在本表）；`recent(n)` 用 `Files.readAllLines` 整读全文件；不净化（ESC/控制字符原样落盘并回显到终端）；POSIX 按 umask 建文件（可能含粘贴的密钥） | ✅ 已修（第 15 批，补登挂账） | `append` 前超软上限 512KiB（系统属性 `jcc.history.maxBytes` 可覆盖）轮转到 `history.1`（只留一代）；POSIX 首次创建即 0600 + 对已存在文件收紧；`recent` 改流式逐行 + `ArrayDeque` 只留尾 n 条；新增 `sanitize`（`Tui.stripAnsi` + 其余 ISO 控制字符折叠为空格）并在 `append`/`recent` 双向净化；`InputHistoryGuardTest` 6 例（旧实现 12 例中 4 失败 → 恢复后 12/12 绿） | 09-13 报告 2.37 / 11-01 复审 §5.5 / 第 15 批 §0 / §1 / §2 |
| 2.25 | `Session.summaryLine`（`/sessions` 列表逐行调用）走 `resume(file)` 整读整份转写，且带三类副作用：`cleanupStaleTmpFiles` 删 `.tmp`、`repairOrphanToolUses` 占位修复并打 stderr「[提示]」、坏行打「[警告]」（11-01 复审 §5.5，此前漏记在本表） | ✅ 已修（第 16 批，补登挂账） | 新增 `readMetaNameOnly`：流式读转写头部最多 20 行找 `session_meta` 并取 `name`（与 `displayName` 同口径），无则回落 `firstUserSnippet`（前 60 行）；不调用 `resume` → 零删除副作用、零 stderr 噪声、不整读大文件；`IOException` 仍报「(读取失败)」；`SessionSummaryLineTest` 3 例（旧实现 5 例中 2 失败 → 恢复后全绿） | 11-01 复审 §5.5 / 第 16 批 §0 / §1 / §2 |
| 2.26 | 11-01 复审 §5.5 剩余小项：`Doctor.hooksCheck` 直读 `System.getenv("JCC_TRUST_PROJECT_HOOKS")` 破坏可测口径；`UiState.appendBlock` 锁约定未入 Javadoc；`Keys` CSI 注释与实现不符；另 `Session` 类 Javadoc 仍写已由 G66 修复的「已知缺陷(未修):非 ASCII 目录碰撞」 | ✅ 已修（第 17 批） | `Doctor.hooksCheck(Path, Map)` + `SettingsManager.loadHooks(Path, Map)` 注入 env 重载，`Cli.doctorItems` 传同一份 `env`；`DoctorTest.hooksCheckHonorsInjectedTrustEnv` +1 例（旧实现缺重载编译红 → 恢复后 12/12 绿）；`Session` 类注释改 `projectKey` 真实口径并删过期缺陷段；`UiState.appendBlock` Javadoc 写明调用方须持 `state` 锁；`Keys` CSI 注释按实现子集重写（纯注释，零行为变化） | 11-01 复审 §5.5 / 第 17 批 §0 / §1 / §2 |
| 2.27 | 两处「只需前 N 字符展示」的预览路径仍 `Files.readString` 整读全文：`AtMention.quoteBlock`（`@file` 引用，上限 2000 字符）、`ProjectContext.readTruncated`（`JCC.md` 约定，上限 4000 字符）；超大文件吃满内存，且前缀之后任意非法 UTF-8 字节会让整个引用/约定被跳过 | ✅ 已修（第 21 批，新发现） | 新增唯一有界前缀出口 `tool/TextFilePrefix`（`InputStreamReader` + UTF-8 `REPORT` 增量解码，最多读 `maxChars+1` 字符：多读 1 字符供 `TruncateService.safeCut` 判断代理对跨界；`truncated()` 标记；前缀内非法 UTF-8 仍抛 `IOException`，前缀之后不再阻断预览）；`AtMention` / `ProjectContext` 接入，输出文案逐字不变；新增 `TextFilePrefixTest` 7 例 + `AtMentionTest` +1 + `ProjectContextTest` +1（旧调用方 2 失败 → 恢复后全绿）；测试 2687→2696；详见 [第 21 批报告](code-review-2026-12-16-批次21-文本前缀有界读取收口.md) | 第 21 批 §0 / §1 / §2 |
| 2.28 | `--resume` 传相对路径（USAGE 写明支持「会话ID或路径」）必定恢复失败：`openResumedSession` 把相对 `Path` 直接交给 `cwd(绝对).relativize(相对)` 抛 `IllegalArgumentException: 'other' is a different type of Path`；跨盘符绝对路径同样在展示用 `relativize` 处抛异常阻断恢复；非法路径字符（NUL、Windows `* ? "` 等）把 JDK `InvalidPathException` 原始文案直接甩给用户 | ✅ 已修（第 22 批，新发现） | 新增 `Cli.resolveSessionTranscript(String, Path)`：含分隔符或以 `.jsonl` 结尾时 `Path.of` → 相对路径按 cwd 解析 → `toAbsolutePath().normalize()`，`InvalidPathException` 转 `IOException("无效的会话路径: …")`；id 前缀匹配结果同样规范化；新增 `Cli.displaySessionPath(Path, Path)`：同根相对化、跨盘符/不同根退回绝对路径；`openResumedSession` 改调两函数（交互恢复与 `--resume -p` 无头恢复同时修复）；`CliNonInteractiveRunTest` +2 例（相对路径端到端、NUL 路径可读报错）+ 新增 `SessionResumePathTest` 6 例；旧实现 18 例中 2 失败 → 恢复后定向 82/82、全量 2704 例绿；测试 2696→2704；详见 [第 22 批报告](code-review-2026-12-16-批次22-resume路径解析与展示健壮性.md) | 第 22 批 §0 / §1 / §2 |
| 2.29 | 三处 CLI 路径参数未兜 `InvalidPathException`（NUL / Windows `* ? "` 等）：`--system-prompt` 启动直接崩溃；`--json-schema` 绕过「退出码 2 + 可读报错」；`/export` 非法文件名打断 REPL/TUI（调用方只 catch `IOException`） | ✅ 已修（第 24 批，新发现；第 22 批报告 §4 已点名） | `assembledSystemPrompt` 非法 override 路径 → `[警告] --system-prompt 路径无效` 并退回默认；`JsonSchemaGuard.readSchema` 非法路径 → `IOException("无效的 JSON Schema 路径: …")`（`Cli.run` catch 后退出码 2）；`exportMarkdown` 非法文件名 → `IOException("导出路径无效: …")`（越界/绝对路径拒绝语义文案不变；`PathBoundaryDisciplineTest` `/export` 豁免键同步新行，未放宽规则）；新增测试 5 例（CliHelpersTest +2 / JsonSchemaGuardTest +1 / CliNonInteractiveRunTest +2）；旧实现 66 例中 2 失败 + 3 错误 → 恢复后全量 2709 例绿；测试 2704→2709；详见 [第 24 批报告](code-review-2026-12-17-批次24-CLI路径参数非法字符健壮性.md) | 第 24 批 §0 / §1 / §2 |
| 2.30 | `ChangeDiff.changes` 对当前文件无大小上界：基线快照受 `Checkpoints.MAX_BLOB_BYTES`(10MB) 约束，但会话期间被外部改到 GB 级的文件在 `/diff` 会被 `Files.readString` 整读进堆 → OOM（TUI `/diff` summary 同样触发） | ✅ 已修（第 25 批，新发现） | 读当前文件前 `Files.size(current) > Checkpoints.MAX_BLOB_BYTES` 检查，超限 `FileChange(path,0,0,null,"(当前文件超过 10MB,跳过行对照)")` 直接跳过整读；`render`/`renderFile` 原样展示提示；`ChangeDiffTest.oversizedCurrentFileIsSkippedInsteadOfReadWholly` +1 例（旧实现 1 失败 → 恢复后全量 2710 例绿）；测试 2709→2710；详见 [第 25 批报告](code-review-2026-12-17-批次25-diff当前文件超大跳过整读.md) | 第 25 批 §0 / §1 / §2 |
| 2.31 | `--serve` 无优雅停机：全仓无 shutdown hook，Ctrl+C / SIGTERM 时在途 `/run` 可能被掐断、结果不落盘（README 已知限制） | ✅ 已修（第 26 批，发布后改进） | `HeadlessHttpServer.stopGracefully(graceMillis)`：置 `stopping` 拒绝新 `/run`（503）、等在途 `activeRuns` 归零（有界），再 `stop()`；`Cli` 注册 `jcc-serve-shutdown` hook（宽限 `SERVE_SHUTDOWN_GRACE_MS=10s`）并在 finally 移除；`HeadlessHttpServerTest` +2 例（等待在途完成 / 卡死时有界返回）；README 已知限制删该行、补 10s 宽限说明；测试 2710→2713（含 VersionE2eTest +1） | 第 26 批改进记录 |

---

## 3. 待拍板决策（**需齐工定，不是技术缺陷**）

| # | 决策点 | 选项 | 影响 |
|---|---|---|---|
| **3.1** | ~~**`rawPost` 超限语义**（§2.1 立项时一并定）~~ → **已定(第7批)=② 报错终止** | ① 截断并给模型可读提示 **② 报错终止（已选）** ③ 落盘给路径 | 实现：超限抛 `IOException`，cause 链带 `ResponseBodyTooLargeException`（含已读/上限），默认 4MiB，接缝为**系统属性** `jcc.http.max.response.bytes`（非 `JCC_*` 环境变量，故不进 `EnvVarDocDisciplineTest` 清单）。①③ 留待后续。`WithRetry` 已按 marker 类型短路「一律不重试」（批次 7 收尾轮）。**第 8 批 A 路口径更正**：`shouldRetry` 的唯一生产调用点是 `AgentLoop:621`，包的是 `provider.stream()`；MCP 传输层**根本不走 WithRetry**，故该短路对 MCP 响应体是防御性空转（不是缺陷，但别写成「所有路径都遵守」）。DELETE 的 `catch(Exception ignored)` 是设计如此 |
| **3.2** | ~~**JCC_* 代理变量是"完全接管"还是"只覆盖显式配置的 scheme"**~~ → **已决策(第19批)=② 只覆盖显式配置的 scheme、未配置的 scheme 沿用 JVM 默认** | ① 现状：任一 JCC 变量非空即返回自定义 `Selector`，系统属性全失效 ② 未配置的 scheme 沿用 JVM 默认（已选） | 决策②已落地：`ProxySettings.Selector` 在 `addr == null` 时改 `jvmFallback(uri)` 委托 `ProxySelector.getDefault()`（捕获自 `fromEnvMap` 调用时；null/空/异常/自引用保守直连）；回环与 NO_PROXY 命中仍在回落之前先判（命中恒直连）。既有测试 `unconfiguredSchemeFallsBackToDirect` 改写为 `unconfiguredSchemeFallsBackToJvmDefault`（安装假默认选择器，避免"测试环境无系统属性代理"的假绿），新增 `noProxyRulesOverrideJvmDefaultAndLoopbackStaysDirect`（含 C3 只配 NO_PROXY 场景）；旧实现 2 失败 → 恢复后全绿；详见 [第 19 批报告](code-review-2026-12-16-批次19-代理语义决策②未配置scheme回落JVM默认.md) |
| **3.3** | ~~**8.4 根治接受 90% 捕获率吗**（§1.1 立项时定）~~ → **已决策(第18批)=② 书面接受 90% + close 有界超时兜底** | ① 批准 `CREATE_SUSPENDED` 启动改造换 100% ② 书面接受 90% + close 有界超时兜底（已选） | 决策②已落地：`StdioTransport.close()` 改为有界关闭（`READER_CLOSE_TIMEOUT_MS=2000` + 虚拟线程），不动 stdout/stderr 管道与 ADR-006 语义；残余限制见 §1.1。① 的 Job Object + `CREATE_SUSPENDED` 路径保留为未来可选根治方案（需扩权 pom jna scope + native 反射配置 + 重验三条语义） |
| **3.4** | **`/export` 是否收口 `isInside`** | ① 现状：目标来自**用户输入**非模型，`PathBoundaryDisciplineTest` 已豁免并写明"若将来支持模型构造路径必须改回 isInside" ② 现在就收口 | 批次 1 §4 已判定为**有意识取舍、不动**；仅在威胁模型变化时重开 |
| **3.5** | **权限规则大小写是否按平台分化** | ① 现状：按字面大小写匹配，README 已知限制表已告知 Windows/macOS 上 `.env` vs `.ENV` 的坑 ② 仅当 `os.name` 表明不敏感时 `equalsIgnoreCase` | 作者已选"文档告知"；改机制会在 Linux case-sensitive 卷上误伤 `Config.java` vs `config.java`、扩大 deny 面 |
| **3.6** | **WebSearch SSRF 是否收口** | ① 现状 `followRedirects(NORMAL)`，主机来自环境变量、query 已 URL 编码 ② 与 WebFetch 共用 SafeRedirects 逐跳复检 | 四批独立复核 §6 已复核论证"不是模型可用绕过"，定性不修；工程记录 R546 段曾把它列成待办，口径以本文件为准 |
| **3.7** | **LICENSE / 0.9 发布物 / CI** | 部分完成（第 60 批）：`LICENSE` 已按 owner 决定补齐 Apache License 2.0 全文并更新 README/README.en 许可段、NOTICE 与 pom `<licenses>`；`.gitee/workflows/build.yml` 已改写为 Gitee Go 语法（`build@maven` JDK21/Maven3.9.9），云端实际运行仍需 Gitee 平台/套餐验证；`dist/jcc-0.9.0/` 仍未挂 Gitee Release，native exe 仍待重建签名 | 团队评审 R539；第 60 批改进记录 |

---

## 4. 已收口（**别再重复查**）

| 项 | 收口于 | 说明 |
|---|---|---|
| 批次 1 的 `6.1 / 6.7 / 7.3 / 7.6` 四项"标未修实际已修" | R548 之前 | 批次 1 核实后判定已修，未动代码 |
| `FileStateCache` 大小写"缺陷" | R548 | **审查结论本身有误**，`WindowsPath.equals` 本来折叠大小写；`FileStateCacheTest` 已用源码扫描守住"不得加 toLowerCase" |
| 8.4「只关底层流」修法 | 批次 1 §2.3 | 对照实验（原版 4002ms / 修复版 4004ms 都挂）**实测无效并撤回**，改动与纪律测试一并删除 |
| `Cli.java:641 /export` | 批次 1 §4 | 判定为有意识取舍，代码未改，豁免理由已写进纪律测试 |
| ADR-003 只读清单漂移（§7.7） | R548 | ADR-003:30 已校正、:32-43 补注齐全 |
| pre-push 门禁未入库（09-15 报告） | 后续轮 | `.githooks/pre-push`、`scripts/pre-push-check.sh` 均已入库，README:154 已补启用步骤 |
| 复合命令常量未收敛（10-23 报告） | R539 | `CONNECTOR_CHARS` 唯一真相源，`PermissionGate:289-308` |
| `TestsPassValidator` 三口径 / `AnthropicProvider` index / JSON 转义单一出口（11-01 分期复审 §1.11/§4.5/§6） | R545/R546 | 该报告 §7 已补注"转已修" |
| `JCC_TRUST_PROJECT_PERMISSIONS` 文档声明但源码不读 | **第 4 批** | README:382 已改为真实口径（`p` 永久允许登记台账 / `JCC_TRUST_PROJECT_HOOKS=1`）；源码无需改 |
| Goal 工具行参数/描述全错 | **第 4 批** | README 工具表已改为 `goal` + `action(get/complete/blocked)` |
| ADR-011「不做缓存」/ ADR-008「取消走 InterruptedException」/ ADR-010 工具名前缀 | **第 4 批** | 三份 ADR 均加"演进说明"补注，**原文保留不删** |
| 三处状态行 + 工程记录当前位置 | **第 4 批** | 统一到 R548 / 2560(4 skipped) / 430 篇(至 450) / 0.7.0；工程记录采用覆盖制，旧段标为历史快照 |
| 分期分批 Code Review 第 1~4 批 | `299f580` / `f7d6f5e` / `9c2be44` / 本批 | 四批进度表在各报告的"待启动"字样已是历史值 |
| §2.7 Hooks 外层注入（子代理重复 SessionStart） | **第 6 批** | 新增注入构造重载 + 唯一装配出口；子代理复用外层 Hooks 并跳过 fire；public 构造签名零改动、headless/serve 全路径覆盖；`SubAgentHooksReuseTest` 2 例先红后绿（3 子代理 4 次 → 1 次、并发 4 子代理 5 次 → 1 次）。遗留见 `2.13` |
| 专家复核：静默截断探测回归 / 两个独立 256 / 250ms 魔法值 | **第 8 批专家复核** | 新增 `BoundedReads.readPrefix`；`DRAIN_PUSH_BUDGET` 直接取 `HttpTransport.PUSH_QUEUE_CAPACITY` 并加恒等断言；超时提常量；30000 组 SSE 模糊 + 240 组语义等价 + 状态机审计确认其余改动无回归 |
| 2026-11-27 收尾提交（`aac983f`）复核与口径校准 | **第 9 批** | 4 处生产改动（POST 响应体空闲看门狗 / `taskkill` 回退 / 同源主机名 / 回调隔离）无逻辑回归；4 组注释/文档口径漂移校准；补 8 例测试（`readStringWithIdleTimeout` 直测 4、§2.20 先红后绿锚点 1、`ProcessTreeTest` 3）；详见 [第 9 批报告](code-review-2026-12-16-批次9-收尾提交复核与口径校准.md) |
| §2.19 `taskkill` 失败回退分支可测化 | **第 10 批（微批）** | `ProcessTree` 加包内可注入重载（生产语义不变）；`ProcessTreeTest` 补 2 例先红后绿的决定论回归（`taskkill=false` → 回退清理父进程与后代进程）；测试 2632→2634；详见 [第 10 批报告](code-review-2026-12-16-批次10-ProcessTree回退分支可测化.md) |
| §1.2 provider 相位 ESC 取消盲区（a/b/c 三窗口） | **第 11 批** | 新增 `net/CancellableHttp`（sendAsync+轮询取消）与 `IdleGuard` 取消感知变体；两个 provider 接入；`ProviderCancelWindowTest` 6 例（两 provider × 三窗口，先红后绿）+ `IdleGuardTest` 3 例；测试 2634→2643；详见 [第 11 批报告](code-review-2026-12-16-批次11-provider取消盲区三窗口收口.md) |
| provider 错误响应体读取盲区（§2.21） | **第 12 批** | 两个 provider 的 `>=300` 错误响应体读取套上「空闲看门狗 + 取消轮询」，保留 `HttpStatusException` 状态码语义；`ProviderErrorBodyGuardTest` 6 例（取消 / 空闲超时 / 完整错误体对照，旧实现 4 失败 → 恢复后 6/6 绿）；测试 2643→2649；详见 [第 12 批报告](code-review-2026-12-16-批次12-provider错误响应体读取盲区.md) |
| 剩余 `ofString` 调用点响应体时间界收口（§2.22） | **第 13 批** | 新增 `BoundedBodyHandlers.sendAndRead` + `BoundedResponse`；`ModelDiscovery` / `OAuthFlow`×2 接入空闲看门狗（`min(全局 idle, 自身头超时)`）；`HttpTransport.close()` DELETE 改 `ofInputStream()` 立即关流；`BoundedReadsDisciplineTest` 新增零豁免规则禁止生产再用 `ofString`（5→6 例）并切换自检目标；新增/扩充 5 例（旧实现 6 失败 → 恢复后全绿）；测试 2649→2654；详见 [第 13 批报告](code-review-2026-12-16-批次13-剩余ofString调用点响应体时间界收口.md) |
| 子进程输出抽干统一收口（§2.23） | **第 14 批** | 新增 `ProcessOutputDrain`（`Head`/`Tail`：`InputStreamReader` 增量解码 + 有界缓冲）；`TestsPassValidator` / `Hooks` / `Cli.runGit` 三处接入，`Hooks` 超限附截断提示；新增 16 例（`ProcessOutputDrainTest` 10 / `HooksOutputBoundTest` 2 / `TestsPassValidatorTailTest` 2 / `ProcessOutputDisciplineTest` 2，旧实现 3 失败 → 恢复后全绿）；测试 2654→2670；详见 [第 14 批报告](code-review-2026-12-16-批次14-子进程输出抽干统一收口.md) |
| `InputHistory` 无上限 / 整读 / 不净化 / 权限（§2.24） | **第 15 批** | 补登 09-13 报告 2.37 与 11-01 复审 §5.5 长期挂账；`append` 超 512KiB 轮转 `history.1` + POSIX 0600；`recent` 流式尾部读 + 双向净化（`Tui.stripAnsi` + ISO 控制字符折叠）；`InputHistoryGuardTest` 6 例（旧实现 4 失败 → 恢复后全绿）；测试 2670→2676；详见 [第 15 批报告](code-review-2026-12-16-批次15-InputHistory无上限与净化收口.md) |
| `Session.summaryLine` 列表路径副作用与整读（§2.25） | **第 16 批** | 补登 11-01 复审 §5.5 长期挂账；`summaryLine` 不再 `resume`，新增 `readMetaNameOnly`（头部 20 行找 meta name）+ `firstUserSnippet` 回落；不删 `.tmp`、不打修复提示/坏行告警、不整读；`SessionSummaryLineTest` 3 例（旧实现 2 失败 → 恢复后全绿）；测试 2676→2679；详见 [第 16 批报告](code-review-2026-12-16-批次16-Session摘要列表去副作用与去整读.md) |
| §5.5 口径校准与 `Doctor.hooksCheck` 注入化（§2.26） | **第 17 批** | `Doctor.hooksCheck(Path, Map)` + `SettingsManager.loadHooks(Path, Map)` 注入 env；`Cli.doctorItems` 传 env；`DoctorTest` +1 例；`Session` 类注释纠偏（删过期「已知缺陷未修」）；`UiState.appendBlock` 锁约定 Javadoc；`Keys` CSI 注释校准；测试 2679→2680；详见 [第 17 批报告](code-review-2026-12-16-批次17-§5.5口径校准与Doctor注入化.md) |
| 8.4 `StdioTransport.close()` 有界超时兜底（§1.1，§3.3 决策②） | **第 18 批** | 决策②：书面接受 ~90% 捕获率 + `reader.close()` 改虚拟线程有界关闭（`READER_CLOSE_TIMEOUT_MS=2000`，超时放弃、幂等）；`StdioTransportCloseBoundedTest` 3 例（含真实两跳逃逸拓扑：旧写法实测挂 12048ms 红 → 恢复后有界返回绿）；测试 2680→2683；详见 [第 18 批报告](code-review-2026-12-16-批次18-8.4close有界超时兜底.md) |
| §3.2 代理语义决策②（§2.6 前半） | **第 19 批** | `Selector` 未配置 scheme 回落 `ProxySelector.getDefault()`（回环/NO_PROXY 先判，显式 scheme 优先）；`ProxySettingsTest` 改写 `unconfiguredSchemeFallsBackToJvmDefault`（假默认选择器防假绿）+ 新增 `noProxyRulesOverrideJvmDefaultAndLoopbackStaysDirect`；旧实现 2 失败 → 恢复后全绿；测试 2683→2684；详见 [第 19 批报告](code-review-2026-12-16-批次19-代理语义决策②未配置scheme回落JVM默认.md) |
| 11-01 复审 §5.5 遗留两项测试基建：`SlashCommandParityTest` 伪断言行为化 + TUI/REPL 逐命令"不崩进程"矩阵 | **第 20 批** | `Fullscreen.slashCommand` 改包内可见 seam（零行为变化）；未知命令源码 grep 断言改行为测试（返回 true + notice 带命令词）；新增 `SlashCommandMatrixTest` 2 例（28+1 全命令 + 畸形参数）与 `CliReplTest` +1 例（REPL 全命令含 `/exit`/`/quit` 两遍，`provider.mainCalls==0`）；M1 兜底 return false 行为测试红、M2 `/todo` handler return false 矩阵红而 parity 仍绿；旧测试均绿；测试 2684→2687；详见 [第 20 批报告](code-review-2026-12-16-批次20-斜杠命令测试基建与逐命令矩阵.md) |
| §2.1 有界读取 / `split` 二次复制 / 3 处裸 `ofString` | **第 8 批** | 统一到 `net/BoundedReads`；5 处平行实现删除；`sseBody.split` 改逐行迭代并补 7 个真实 HttpServer 边界用例；`BoundedReadsDisciplineTest` 零豁免扫描防复发 |
| §2.4 / §2.6 `pollPush` / §2.8 剩余挂账决策收口 | **第 23 批** | §2.4 不设独立 `Future.get` 超时（工具自身超时 + ESC 中断 + `shutdownNow`）；§2.6 `pollPush` 不提供阻塞等待（唯一消费者在三个同步 RPC 前轮询，无独立消费线程）；§2.8 输出槽/命令表合并保留 v0.8 结构性专项；三处代码注释落口径，零行为变化；全量 2704 例不变；详见 [第 23 批报告](code-review-2026-12-17-批次23-剩余挂账决策收口.md) |
| §2.29 CLI 路径参数非法字符 | **第 24 批** | `--system-prompt` 非法路径告警退回默认；`--json-schema` 非法路径转 `IOException` → 退出码 2；`/export` 非法文件名转 `IOException` → REPL/TUI「导出失败」；越界语义不变；5 例新测试（旧实现 5 红）→ 全量 2709 例绿 |
| §2.30 `/diff` 当前文件超大 | **第 25 批** | 当前文件超 `Checkpoints.MAX_BLOB_BYTES`(10MB) 跳过整读并提示「当前文件超过 10MB,跳过行对照」；+1 例测试（旧实现 1 红）→ 全量 2710 例绿 |
| 版本推进 0.8.0 | **发布轮（2026-12-17）** | 第 1~25 批 review 收口后 `pom.xml` = `Cli.VERSION` = `0.8.0`，README / README.en / USAGE / SRS / 工程记录同步；全量 2710 例与 release 构建通过；tag `v0.8.0`（旧 `v0.7.0` 不动） |
| 第 26 批发布后质量收口 | **第 26 批（2026-12-17）** | CLI help 去死版本号；README.en / 开发指南 2514→2713；`VersionE2eTest` +1 当前态文档版本一致性守护；清 11 条 javac 告警（主 3 + 测 8）；`--serve` 优雅停机（§2.31）；CHANGELOG + Wrapper SHA-256；测试 2710→2713；详见 [改进记录](改进记录-2026-12-17-发布后质量收口与serve优雅停机.md) |
| 斜杠命令路由单一来源（§2.8 第一阶段） | **第 27 批（2026-12-17）** | `SlashCommands.parse` 统一主名/别名/参数边界；TUI 改 `dispatchSlash` switch；REPL 统一 `cmd` 主名分支；`SlashCommandsTest` +5、`SlashCommandParityTest` 改为分派覆盖守护；测试 2713→2718；详见 [第 27 批改进记录](改进记录-2026-12-17-批次27-斜杠命令路由单一来源.md) |
| 测试覆盖补强：WebSearch 与 OpenAI 协议契约 | **第 28 批（2026-12-17）** | `WebSearchTool` 增加包内可注入端点构造接缝（生产语义不变）；`WebSearchToolTest` 扩至 9 例（正常/空 query/非 200/空结果/畸形跳转/空闲超时），指令覆盖率 54.2%→91.8%；新增 `OpenAICompatContractTest` 11 例（请求体映射/system/工具结果/tools 空描述/usage/SSE error/缺 [DONE]/坏入参/停因/缺 id），`OpenAICompatProvider` 73.1%→93.3%；测试 2718→2735，总指令覆盖率 85.6%→86.5%；详见 [第 28 批改进记录](改进记录-2026-12-17-批次28-测试覆盖补强WebSearch与OpenAI协议契约.md) |
| 定向变异测试与存活点补强 | **第 29 批（2026-12-17）** | 对第 28 批补强的两类跑定向 PIT（`-DtargetClasses=...`）：`WebSearchTool` 31/38 killed（82%，强度 82%，比补测前 25/37、强度 74% 提升）；`OpenAICompatProvider` 106/122 killed（87%，强度 89%，比补测前 81/119、强度 76% 提升）。新增 `endpoint(String)` / `fromEnvValues` / `includeUsageFor` 纯函数接缝与 16 例测试（空 query 外新增 spec/MAX_RESULTS 封顶/中断恢复/300 边界/取消监听器/[DONE] 后尾随 usage/乱序 index/SSE 空闲看门狗等）；测试 2735→2751，总指令覆盖率 86.5%→86.6%；全三包 PIT 基线仍未刷新；详见 [第 29 批改进记录](改进记录-2026-12-17-批次29-定向变异测试与存活点补强.md) |
| CancellableHttp 直测补齐 | **第 30 批（2026-12-17）** | 新增 `CancellableHttpTest` 11 例（真实本地 HttpServer：成功未取消/null 条件/轮询等待/HttpTimeoutException 传播/连接失败/取消有界不置中断/真实中断恢复标记；手写 FakeHttpClient：RuntimeException/Error/受检异常传播，以及取消与中断后迟到响应体关闭）；`CancellableHttp` 指令覆盖率 42.0%→98.9%、分支 100%，定向 PIT 11/11（9 KILLED + 2 TIMED_OUT，SURVIVED 0，强度 100%）；测试 2751→2762，总指令覆盖率 86.6%→86.8%；全三包 PIT 基线仍未刷新；详见 [第 30 批改进记录](改进记录-2026-12-17-批次30-CancellableHttp直测补齐与变异验证.md) |
| OAuthTokenManager 刷新路径与 McpResourceTool 洼地补齐 | **第 31 批（2026-12-17）** | `OAuthTokenManager` 增加包内可控时钟构造接缝（生产仍用 `System::currentTimeMillis`），新增 3 例覆盖到期前短路、到期成功刷新与 60s/半周期余量边界、刷新失败清空缓存并包装错误、无 refresh_token 失效路径；`OAuthTokenManagerTest` 6→9 例，覆盖率 68.6%→100%、分支 100%，定向 PIT 9/18→17/18（94%，无覆盖 0，剩 1 个无 refresh 分支 invalidate 等价变异）；`McpWrapperToolTest` 7→9 例补资源/模板清单 description 与协议错误包装，`McpResourceTool` 覆盖率 65.2%→100%、分支 92.9%，定向 PIT 5/8→8/8（100%）；测试 2762→2767，总指令覆盖率 86.8%→87.0%；全三包 PIT 基线仍未刷新；详见 [第 31 批改进记录](改进记录-2026-12-17-批次31-OAuthTokenManager与McpResourceTool测试洼地补齐.md) |
| Providers 环境解析接缝与测试补强 | **第 32 批（2026-12-17）** | `Providers` 新增包内 `resolve(Map, modelOverride)`/`Selection` 纯函数接缝（生产仍传 `System.getenv()`，行为不变）与 `validateKey(..., env)` 重载；新增 `ProvidersResolveTest` 5 例覆盖缺省/空白回落、trim+lower+别名、未知 provider、缺失/空白 key 与已检测 key 提示、模型优先级；`Providers` 覆盖率 62.3%→86.9%（分支 90%），定向 PIT 21/33→34/36（94%，无覆盖 7→2，强度 100%）；测试 2767→2772，总指令覆盖率 87.0%→87.1%；全三包 PIT 基线仍未刷新；详见 [第 32 批改进记录](改进记录-2026-12-17-批次32-Providers环境解析接缝与测试补强.md) |
| WebFetchTool 契约与边界补测 | **第 33 批（2026-12-17）** | 新增 `WebFetchToolContractTest` 17 例：spec/空白与无 scheme 拒绝/纯文本不误剥/300 重定向跟随与 400 不跟随/重定向循环 5 跳上限/缺或空白 Location/非法协议/无主机名/allowPrivate 属性与 env 回落/线程中断/200 与 404 响应体空闲看门狗/maxChars 恰等值不截断/实体解码（十进制、十六进制、非法、未知、缺分号、10 字符窗口）/IPv6 ULA 边界；`WebFetchTool` 覆盖率 77.4%→92.3%（分支 85.0%），定向 PIT 53/97→82/97（85%，无覆盖 9→1，强度 60%→85%）；测试 2772→2789，总指令覆盖率 87.1%→87.3%；全三包 PIT 基线仍未刷新；详见 [第 33 批改进记录](改进记录-2026-12-17-批次33-WebFetchTool契约与边界补测.md) |
| McpTool 与 McpPromptTool 适配层补测 | **第 34 批（2026-12-17）** | `McpWrapperToolTest` 9→13 例：注册名 null/空白/字符边界/128 长度预算与截断、`serverNameOf` 覆盖三类适配器与普通工具、注册碰撞告警（跨 server 与同 server 两分支）及按净化名注销、`McpPromptTool` 提示词清单 description、对象 arguments 透传与协议错误包装；`McpTool` 覆盖率 77.9%→94.5%（分支 97.7%），定向 PIT 28/48→45/48（94%，无覆盖 8→0）；`McpPromptTool` 覆盖率 77.7%→100%，定向 PIT 4/7→6/7（86%，无覆盖 2→0）；测试 2789→2793，总指令覆盖率 87.3%→87.5%；全三包 PIT 基线仍未刷新；详见 [第 34 批改进记录](改进记录-2026-12-17-批次34-McpTool与McpPromptTool补测.md) |
| TUI 状态行与按键解析边界补测 | **第 35 批（2026-12-17）** | 修复 `Tui.footer` 在 sessionLabel 空白时仍残留一个 ` | ` 分隔符（与 Javadoc“空白段连同分隔符不出现”对齐）；`TuiTest` 4→6 例覆盖状态行空白段/着色与 OSC 保留；新增 `TuiEnabledEnvTest` 通过子进程验证 `JCC_ANSI=0/false/FALSE/1`、`NO_COLOR` 存在即禁用；`KeysTest` 14→18 例覆盖超时/EOF、LF/Tab/Ctrl+L、未知 ESC、截断 CSI、参数 0/9/分号边界、粘贴超时/尾随 ESC/20 万上限与剩余字符留存；`Keys` 覆盖率 83.3%→92.0%，定向 PIT 44/61→60/61（98%，无覆盖 0）；`Tui` 75.3%→78.7%，定向 PIT 13/23→18/23（覆盖变异全杀，强度 100%，enabled 5 个因 PIT 不采集子进程而记无覆盖但行为已由子进程测守护）；测试 2793→2800，总指令覆盖率保持 87.5%（本地 87.59%）；全三包 PIT 基线仍未刷新；详见 [第 35 批改进记录](改进记录-2026-12-17-批次35-Tui与Keys边界补测.md) |
| Glob/Read 契约与边界补测 | **第 36 批（2026-12-17）** | `GlobToolTest` 3→7 例：空白 pattern/缺目录拒绝、目录不匹配为文件（符号链接过滤按环境权限尝试）、201 文件截断至 200 并报总数、嵌套相对路径统一 `/` 与排序；`ReadToolContractTest` 新增 12 例：目录清单排序/dir-file 前缀/200 条上限/根目录回退、asker 拒绝与越界目录放行、仅 limit 进入行窗与 limit<=0 视为不限、offset/limit/剩余行数边界、1M 恰等不截断、单行超限与流式预算边界（999799 恰好接受 / 999800 拒绝）、2M 精确阈值非流式、流式首行超限窗口越界、markRead 指纹；`GlobTool` 覆盖率 83.3%→94.3%，定向 PIT 9/18→16/18（89%，无覆盖 0）；`ReadTool` 覆盖率 81.6%→99.3%（分支 95.7%），定向 PIT 32/64→58/64（91%，无覆盖 9→0）；测试 2800→2816，总指令覆盖率 87.5%→87.8%；全三包 PIT 基线仍未刷新；详见 [第 36 批改进记录](改进记录-2026-12-17-批次36-Glob与Read契约边界补测.md) |
| Doctor 自检契约与边界补测 | **第 37 批（2026-12-17）** | 新增 `DoctorContractTest` 7 例：maskKey 4/5 字符与 strip 边界、空白 key 与 null provider、render 全正常/仅 WARN/仅 FAIL 文案、settingsCheck 双层路径分隔符与全局不存在提示、hooksCheck 公开重载/null env/空配置/未信任 WARN/信任后 PostToolUse+Stop 计数、mcpCheck 未授权 WARN/授权零连接 WARN/全部连接 OK、sessionsCheck 项目键与可恢复数、connectivity 本地空模型表 WARN 与 2 模型 OK（含 anthropicStyle）；`Doctor` 覆盖率 81.6%→93.7%（分支 96.7%），定向 PIT 33/58→54/58（93%，无覆盖 14→2，强度 96%）；测试 2816→2823，总指令覆盖率 87.8%→88.0%；全三包 PIT 基线仍未刷新；详见 [第 37 批改进记录](改进记录-2026-12-17-批次37-Doctor自检契约边界补测.md) |
| BashTool 契约与流捕获边界补测 | **第 38 批（2026-12-17）** | 新增 `BashToolContractTest` 7 例：空白 command 拒绝与 spec 契约、exitDescription 全部已知码与未知码、outputBudget 下界边界、StreamCapture 恰 30000/超 30001/跨块 3 字节 UTF-8/读错误忽略、超大 timeout 截断提示与 0/负/非整数回落、stdout+stderr 双超大触发总预算分配与 footer 保留；`BashTool` 覆盖率 76.4%→92.0%（分支 61.8%→80.0%）；测试 2823→2830，总指令覆盖率 88.0%→88.2%；定向 PIT 未重跑（Bash 超时/子进程慢测试使全量变异成本过高）；全三包 PIT 基线仍未刷新；详见 [第 38 批改进记录](改进记录-2026-12-17-批次38-BashTool契约与流捕获边界补测.md) |
| ChangeDiff 契约与边界补测 | **第 39 批（2026-12-17）** | 新增 `ChangeDiffContractTest` 10 例：render/summary 合计、renderFile 选择第二文件与未知目标文案、normalize null/空白/非法路径、diffLines 全等/仅后缀/纯删/纯插/多行 LCS、compress 空/7 行边界/头尾中折叠与精确计数、二进制当前文件跳过、恰 400 行不截断与 402 行截断并显示 note、超 MAX_CELLS 块级对照与恰 4,000,000 单元仍走 LCS；`ChangeDiff` 覆盖率 87.7%→97.1%（分支 98.2%），定向 PIT 74/122→105/122 detected（101 killed+4 timed_out，86%，无覆盖 2→0，强度 86%）；测试 2830→2840，总指令覆盖率 88.2%→88.3%；全三包 PIT 基线仍未刷新；详见 [第 39 批改进记录](改进记录-2026-12-17-批次39-ChangeDiff契约与边界补测.md) |
| OAuthFlow 契约与边界补测 | **第 40 批（2026-12-17）** | 新增 `OAuthFlowContractTest` 6 例：parseChallenge 下标 0/无引号空格截断/尾逗号/带引号后续参数/空白值与空串；authorizeUrl 已有 query 改用 `&` 与 urlEncode 全字符族边界（unreserved 边界、标点、空格、UTF-8 多字节）；废弃 4 参 exchangeCode 固定 callback 与请求体编码；exchangeCode 缺/空白 access_token、非 200 与缺省字段；refreshToken 空白 token、保留旧 refresh、轮换与 503；线程预中断时 exchange/refresh 包装错误并恢复中断标记；`OAuthFlow` 覆盖率 86.8%→93.9%（分支 94.6%），定向 PIT 36/57→50/57（88%，无覆盖 3→0，强度 88%）；测试 2840→2846，总指令覆盖率 88.3%→88.4%；全三包 PIT 基线仍未刷新；详见 [第 40 批改进记录](改进记录-2026-12-17-批次40-OAuthFlow契约与边界补测.md) |
| 文档分层治理与统一索引 | **第 41 批（2026-12-17）** | 新增 `docs/README.md` 四层入口（当前权威 / 迭代记录快照 / 专题笔记 / 维护规则），根 README 与 README.en 可达；新增 `DocsIndexDisciplineTest` 2 例校验索引全部相对链接存在、权威文档与专题目录齐全、旧报告不删规则；测试 2846→2848，总指令覆盖率保持 88.4%；详见 [第 41 批改进记录](改进记录-2026-12-17-批次41-文档分层治理与索引.md) |
| 版本推进 0.9.0 | **第 42 批（2026-12-17）** | `pom.xml` = `Cli.VERSION` = `0.9.0`；README / README.en / USAGE / SRS / OPEN-ITEMS / 工程记录 / CHANGELOG 同步；`scripts/release.sh` 生成 `dist/jcc-0.9.0/` 并版本冒烟通过；全量 2848 例保持；tag `v0.9.0`；详见 [第 42 批改进记录](改进记录-2026-12-17-批次42-0.9.0版本发布.md) |
| 斜杠命令输出槽与共享 handler（§2.8 第二阶段） | **第 43 批（2026-12-18）** | 新增 `SlashOutput`（full/notice 双槽 + 单行摘要）与 `SlashHandlers`（`/tasks`、`/sessions`、`/cleanup`、`/export`、`/audit`、`/mcp` 6 条命令参数解析/副作用/摘要单一实现）；REPL 与 TUI 只选各自输出槽；新增 `SlashOutputTest` 7 例，测试 2848→2855，指令覆盖率 88.4%→88.6%；详见 [第 43 批改进记录](改进记录-2026-12-18-批次43-斜杠命令输出槽与共享handler.md) |
| 斜杠命令共享 handler 扩展（§2.8 第二阶段） | **第 44 批（2026-12-18）** | 再合并 `/history`、`/usage`、`/mode`、`/todo`、`/effort`、`/trust-hooks`、`/trust-mcp`、`/restore`、`/clear`、`/rewind` 10 条命令（参数解析/副作用/REPL 多行与 TUI 单行双槽）；`SlashOutputTest` 扩至 13 例，测试 2855→2861，指令覆盖率 88.6%→89.0%；详见 [第 44 批改进记录](改进记录-2026-12-18-批次44-斜杠命令共享handler扩展.md) |
| 斜杠命令共享 handler 续并（§2.8 第三阶段） | **第 45 批（2026-12-18）** | 合并 `/compact`、`/status`、`/init`：压缩成功/无内容/中断/出错双端文案、状态页（含 REPL goal 行）与脚手架输出统一走 `SlashHandlers`；`SlashOutputTest` 扩至 16 例并新增 `SlashHandlersCompactTest`，测试 2861→2865，指令覆盖率 89.0%→89.1%；详见 [第 45 批改进记录](改进记录-2026-12-18-批次45-斜杠命令共享handler续并.md) |
| /diff 共享 handler 与 /tasks 参数边界（§2.8 第三阶段） | **第 46 批（2026-12-18）** | `/diff` 迁移到 `SlashHandlers`（REPL 全文 / TUI 摘要双槽，TUI 不计算丢弃的全文，异常统一包装）；`/tasks kill` 只匹配精确词，`/tasks killer` 仍走列表；`SlashOutputTest` 扩至 17 例，测试 2865→2866，指令覆盖率 pre-push 保持 89.1%（本地 CSV 89.2%）；详见 [第 46 批改进记录](改进记录-2026-12-18-批次46-diff共享handler与tasks参数边界.md) |
| 主题与模型列表共享 handler（§2.8 第三阶段） | **第 47 批（2026-12-18）** | `/theme` 解析/持久化/双端文案合并为 `SlashHandlers.theme`（返回主题名供 TUI 切换调色板）；`/models` 清单格式化合并为 `SlashHandlers.models`；`SlashOutputTest` 扩至 18 例，测试 2866→2867，指令覆盖率 89.1%→89.3%（本地 CSV）；详见 [第 47 批改进记录](改进记录-2026-12-18-批次47-主题与模型列表共享handler.md) |
| 非打包环境版本回退修复 | **第 48 批（2026-12-18）** | `Cli.version()` 非打包回退由过期硬编码 `"0.8.0-dev"` 改为单一来源常量 `VERSION`；`VersionE2eTest` 新增回退与 `help` 首行守护，测试 2867→2868，指令覆盖率保持 89.3%（本地 CSV）；详见 [第 48 批改进记录](改进记录-2026-12-18-批次48-版本回退单一来源修复.md) |
| `/doctor` 共享 handler（§2.8 第三阶段） | **第 49 批（2026-12-18）** | 新增 `SlashHandlers.DoctorResult` 与 `SlashHandlers.doctor`，统一静态项收集、子命令解析与非法参数双槽文案；REPL 同步 / TUI 后台 `net` 探测保持；`SlashOutputTest` 扩至 19 例，测试 2868→2869，指令覆盖率 89.3%（本地 CSV）；详见 [第 49 批改进记录](改进记录-2026-12-18-批次49-doctor共享handler.md) |
| `/plan` 共享 handler（§2.8 第三阶段） | **第 50 批（2026-12-18）** | 新增 `SlashHandlers.plan` / `planToggle`，合并 REPL `planFeatures` 双分支与 TUI `hPlan` 取反逻辑；更新 `SlashCommands` 过时注释；`SlashOutputTest` 扩至 20 例，测试 2869→2870，指令覆盖率 89.3%（本地 CSV）；详见 [第 50 批改进记录](改进记录-2026-12-18-批次50-plan共享handler.md) |
| `/model` 解析与文案共享（§2.8 第三阶段） | **第 51 批（2026-12-18）** | 新增 `SlashHandlers.ModelResult` / `model`，统一无参 4 行/单行文案、空白参数与目标模型名解析；REPL 状态重建/异常与 TUI `onModelSwitched` 保持原样；`SlashOutputTest` 扩至 21 例，测试 2870→2871，指令覆盖率 89.3%（本地 CSV）；详见 [第 51 批改进记录](改进记录-2026-12-18-批次51-model解析与文案共享.md) |
| `/goal` 校验器与控制命令分类收口（§2.8 第三阶段） | **第 52 批（2026-12-18）** | `GoalRunner.validatorFor` 统一 `JCC_GOAL_VALIDATE_CMD` 验证器构造，`isControlCommand`/`isControlArg` 统一 busy 放行精确白名单；REPL 同步/TUI 后台执行与 stop 取消语义未动；`GoalRunnerTest` 扩至 10 例，测试 2871→2873，指令覆盖率 89.4%（本地 CSV）；详见 [第 52 批改进记录](改进记录-2026-12-18-批次52-goal校验器与控制分类收口.md) |
| `/help` 命令索引生成收口（§2.8 第三阶段） | **第 53 批（2026-12-18）** | TUI 索引生成迁至 `SlashHandlers.helpIndex`，`Fullscreen.helpText()` 保留委托；REPL 完整帮助与 `--help` 共用 `Cli.help` 未动；`SlashOutputTest` 扩至 22 例，测试 2873→2874，指令覆盖率 89.4%（本地 CSV）；详见 [第 53 批改进记录](改进记录-2026-12-18-批次53-help索引生成收口.md) |
| `Cli` 拆分第一步：帮助文本外移（§2.8） | **第 54 批（2026-12-18）** | 新增 `cli/CliHelp`，`Cli.help` 保留同签名委托；`--help` 与 REPL `/help` 逐字不变；`Cli.java` 2694→2592 行，纯搬迁无新增用例，全量 2874 例、覆盖率 89.4%；详见 [第 54 批改进记录](改进记录-2026-12-18-批次54-Cli拆分帮助文本外移.md) |
| `Cli` 拆分第二步：`--serve` 装配外移（§2.8） | **第 55 批（2026-12-18）** | 新增 `cli/ServeMode.run`，迁入 `HeadlessHttpServer` 装配、shutdown hook 与优雅停机；`Cli.run` 一行委托；`Cli.java` 2592→2543 行，纯搬迁无新增用例，全量 2874 例、覆盖率 89.4%；详见 [第 55 批改进记录](改进记录-2026-12-18-批次55-serve装配外移.md) |
| `Cli` 拆分第三步：`--resume` 装配外移与 EOL 校准（§2.8） | **第 56 批（2026-12-19）** | 新增 `cli/CliResume`，迁入 `ResumedSession`/`openResumedSession`/`resumeSession`/`resumeHeadless`；`Cli` 保留 `resumeMode`/`resolveSessionTranscript`/`displaySessionPath`/`shortSession` 测试入口；统一四个 cli 源文件 LF 与尾换行；`Cli.java` 2543→2421 行，纯搬迁无新增用例，全量 2874 例；详见 [第 56 批改进记录](改进记录-2026-12-19-批次56-会话装配外移与EOL校准.md) |
| `Cli` 拆分第四步：报告纯函数外移与文件数校准（§2.8） | **第 57 批（2026-12-19）** | 新增 `cli/CliReports`，迁入 doctor/tool 计数/`/mcp` 面板/`/audit`/`/usage`/`parseLongOr`/`parseIntOr`/`clip`；`Cli` 保留同签名委托；`OPEN-ITEMS` 主源码文件数 116→120；`Cli.java` 2421→2196 行，纯搬迁无新增用例，全量 2874 例；详见 [第 57 批改进记录](改进记录-2026-12-19-批次57-报告纯函数外移与文件数校准.md) |
| `Cli` 拆分第五步：信任/会话命令纯函数外移（§2.8） | **第 58 批（2026-12-19）** | `CliReports` 新增 `/trust-hooks` 三步重载、`/trust-mcp` 三步重载、`/sessions`/`handleSessionsFrom`、`/cleanup`、`SESSION_FIND_MAX_LINES`/`transcriptContains`；`Cli` 保留同签名委托与测试接缝；`Cli.java` 2196→1992 行，纯搬迁无新增用例，全量 2874 例；详见 [第 58 批改进记录](改进记录-2026-12-19-批次58-信任与会话报告外移.md) |
| `Cli` 拆分第六步：状态/主题/历史辅助外移（§2.8） | **第 59 批（2026-12-19）** | `CliReports` 新增 `historyNotice` 双入口、`normalizeTheme`/`persistTheme`、`applyMode`、`printStatus`/`statusLines`；`Cli` 保留同签名委托；`Cli.java` 1992→1900 行，纯搬迁无新增用例，全量 2874 例；详见 [第 59 批改进记录](改进记录-2026-12-19-批次59-状态主题与历史辅助外移.md) |
| MIT LICENSE 与 Gitee Go 流水线改写（发布治理） | **第 60 批（2026-12-19）** | 新增 MIT `LICENSE` 并更新 README/README.en 许可段；`.gitee/workflows/build.yml` 从 GitHub Actions 语法改写为 Gitee Go（`build@maven`、JDK 21、Maven 3.9.9、`./mvnw` 全量测试+打包+jar 冒烟）；云端运行与套餐插件待平台验证；详见 [第 60 批改进记录](改进记录-2026-12-19-批次60-LICENSE选型与GiteeGo流水线改写.md) |
| PIT 分片入口与 `session` 包实测（变异测试） | **第 61 批（2026-12-19）** | `scripts/pitest.sh` 新增 `PIT_PACKAGE` 分片入口（`targetClasses`/`targetTests` 同包）；`session` 实测 194 mutations / 110 killed（57%）/ strength 67% / line coverage 82%（16s）；`tool`/`loop` 仍受 PIT Minion TIMED_OUT 阻碍，全三包旧基线保留；详见 [第 61 批改进记录](改进记录-2026-12-19-批次61-PIT分片入口与会话包基线刷新.md) |
| 提示词内容信任边界声明（安全边界） | **第 62 批（2026-12-19）** | `Cli.assembledSystemPrompt` 追加模型侧「内容信任边界」声明，明确项目 JCC.md/skills/commands/agents 注入内容为低优先级上下文数据；README/README.en 同步注明硬信任门仍未实现；`CliHelpersTest` +1，测试 2874→2875；详见 [第 62 批改进记录](改进记录-2026-12-19-批次62-提示词内容信任边界声明.md) |
| 切换 Apache License 2.0 许可（许可治理） | **第 63 批（2026-12-19）** | 按 owner 决定将第 60 批 MIT 调整为 Apache License 2.0；替换 `LICENSE` 官方全文、新增 `NOTICE`、`pom.xml` 增加 `<licenses>`、README/README.en 许可段同步；详见 [第 63 批改进记录](改进记录-2026-12-19-批次63-切换Apache-2.0许可.md) |
| 合入用量持久化账本（spike 分支移植） | **第 64 批（2026-12-21）** | 从远端旧分支 `spike/workbuddy-t1-23-usage-persistence`（`8dfed99`）手工移植到当前架构：新增 `UsageRecord`/`UsageLedger`，`Session` 转写持久化 `type=usage` 并在 resume/compact/rewind/reset 重建时保留/重发，`AgentLoop.recordUsage` 同步落盘；`/usage` 支持 `--detail [all]`/`--rebuild`（REPL 多行 / TUI 单行共用 `SlashHandlers.usage`）；缺失 source 默认估算、非法 derivedFrom 判过期、派生视图走 `PathSafety.atomicReplace`；新增测试 18 例，测试 2875→2893；详见 [第 64 批改进记录](改进记录-2026-12-21-批次64-合入用量持久化账本.md) |
| 用量账本复核修正（时序/会话隔离/未知 token） | **第 65 批（2026-12-21）** | 按独立只读复核逐项收口：`Session` 以消息锚点把 usage 行交织回消息间（`firstUserSnippet` 跳过 usage 行）；派生视图按会话落 `<项目键>/<会话id>.json` 且 `stale` 校验 `derivedFrom` 归属；未知 token 单列 `unknown*` 计数、明细显示 `?`；tracker 缺失但有持久化记录时不再自称“尚无用量”；`/clear` 注明用量记录保留；新增 `AgentLoopUsagePersistenceTest` 2 例与参数/时序/隔离/未知值测试共 9 例，测试 2893→2902；详见 [第 65 批改进记录](改进记录-2026-12-21-批次65-用量账本复核修正.md) |
| 用量账本复核补强（测试/文案/Javadoc） | **第 66 批（2026-12-22）** | 按第 65 批独立复核低风险建议补强：`UsagePersistenceTest` 增非 identity preserved 连续两次 compact、旧版本头部 usage 转写 resume 后 compact/rewind、相对 derivedFrom 按 cwd 解析、Windows 大小写不敏感归属 4 例；`CliUsageCommandTest` 增 `--detail all` TUI notice 1 例；`SlashHandlers` 的 `--detail all` notice 指回 `/usage --detail all`；`UsageLedger.rebuild` 补 `@throws IllegalArgumentException` 与 `fileFor` 碰撞说明 Javadoc；测试 2902→2907；详见 [第 66 批改进记录](改进记录-2026-12-22-批次66-复核补强.md) |
| §2.3 轮次边界取消被吞 | **第 8 批** | 清零移到 `runOnce` 入口（1 个生产文件 + 1 条结构纪律测试）；红线测试一行未改、全绿 |
| `flushGetStreamTail` 满队列挂死 / `drainPush` 无界消费 | **第 8 批** | 两个并发缺陷均为「先红后绿 TimeoutException」；详见第 8 批报告 §4 |
| 分期分批 Code Review 第 1~8 批 | `299f580` … `git log -1` | 各报告「待启动 / 未修」字样均为当时快照，当前态一律以本文件为准 |
| 批次 7 收尾轮的 3 个缺陷 | **第 7 批** | ① `BoundedBodyHandlers` 的 `Long.MAX_VALUE` 溢出让正常响应静默变空串 → 钳位改在 long 域再加一（`maxValueLimitDoesNotSilentlyReturnEmptyBody` 2 例）；② `Hooks.WARNED_MATCHERS` check-then-act 并发告警竞态 → `computeIfAbsent` + `Optional<Pattern>` 原子化（32 线程实测 20→1 次）；③ 三处状态行 + 本文件 §0 基线数字漂移 → 统一校准。另把「响应体超限不重试」从消息串偶然改为 `WithRetry` 的 marker 类型契约、`Fullscreen /model` 改走 `Cli.providerForRun` 消除双端漂移并补 `FullscreenModelSwitchTest` 2 例。详见 `code-review-2026-11-15-批次7-交接复核.md` 附录 A/B 与收尾章节 |

---

## 5. 确认健康（第 5 批不必重复查）

以下机制经回归测试 + 探针实测验证，**不是缺陷**（详见批次 2 报告 §4、批次 3 报告各 §"确认健康"）：

- 取消不依赖中断标志；R548 中断毒化修复仍有效；R492 有界关闭有效
- `DeltaTrackingListener` 实测 `same-thread=true`，无需同步；"已产出 delta 不重试"是产品取舍
- `Fullscreen` worker 单例、`busy` 复位覆盖所有出口
- `IdleGuard` 看门狗无竞态、5 个 wrap 调用点全部 close
- `SseFrameParser.flush()` 幂等、三条 SSE 路径无跨流复用（批次 3 C4 已改为每流局部）
- `UsageTracker` 64 线程 128000 次零丢失；`ToolRegistry`/`TodoStore`/`Session`/`HeadlessOutput` 均在锁内且有不可变快照
- **`HeadlessHttpServer` 没有广播队列/订阅者集合**（每个 `/run` 是一次性 SSE），别按"订阅者泄漏"假设复核
- 命令名集合 28 主名 + `/quit`，两端由 `SlashCommandParityTest` 钉住（第 20 批已把未知命令源码 grep 伪断言改为行为测试，并新增 `SlashCommandMatrixTest` / `CliReplTest` 逐命令矩阵）；6 个纯函数两端由 `CommandParityTest` 钉住
- 退出码 0/1/2/4/5/130 实现与文档一致

---

## 6. 纪律测试（**第 5 批已落地 3 条**）

沿用 `SingleExitDisciplineTest` / `PathBoundaryDisciplineTest` / `SlashCommandParityTest` 的源码扫描模式。
**第 5 批已全部落地并全量验证通过**，且三条都做成**零豁免**严格断言：

1. **`EnvVarDocDisciplineTest` ✅ 已落地（3 例）**：从 `src/main` 抽 `getenv`/`readEnv`/`envLong` 的键集合，与单一环境变量清单双向比对，多/少都红 → 根治 §2.9/§2.10 的反复过期。需白名单（无参 `getenv()`、shell 脚本变量、仅注释出现的名字）。
2. **`HelpParityDisciplineTest` ✅ 已落地（1 例，零豁免）**：断言 `Cli.help(out)` 文本包含 `SlashCommands.names()` 全部命令名（现有 `HelpTextTest` 只守 TUI）。只钉**名字覆盖**，不钉逐字文案相同。
3. **`ToolDocDisciplineTest` ✅ 已落地（1 例，零豁免）**：README/USAGE 工具表首列与 `Cli.defaultTools()` + 条件注册做**大小写敏感**比对（`Goal` vs `goal` 当场红）。
4. **明确不建议（仍然有效）**：把"两端 help 文本逐字一致"或"命令分派单一来源"钉成测试 —— 那是 §2.8 挂账的结构性重构，逐字断言等于把未做的重构钉成"已修"。
5. **状态行数字不做硬编码断言**：测试数随每批增长，写死会假红。用本文件的"同步于 `<commit>`"口径即可。

**第 8 批再落地 2 条（均零豁免、自检防零命中假绿）**：

6. **`BoundedReadsDisciplineTest` ✅（6 例）**：全仓源码扫描，禁止 `readNBytes(` 出现在 `net/BoundedReads.java` 之外、禁止第二份 `private static readLimited/readCapped/readBounded`、禁止 `HttpResponse.BodyHandlers.ofString(`、禁止 `sseBody.split(`；第 13 批新增禁止生产代码再调用 `BoundedBodyHandlers.ofString(`（BodyHandler 形态无时间界），自检目标改为 `sendAndRead` / `readStringWithIdleTimeout`。根治「第 7 份平行实现」与「无时间界响应体读取」复发。
8. **`BoundedReadsPrefixTest` ✅（4 例，专家复核新增）**：用「第 N+1 字节被请求就抛异常」的流，钉住静默截断出口**不得探测第 N+1 字节**；同时断言 `readAtMost` 的 capped 判定没有被弱化。这是「字节内容等价 ≠ 读取行为等价」的针对性防线。

7. **`AgentLoopTurnBoundaryCancelDisciplineTest` ✅（1 例）**：断言 `cancelRequested = false` 全仓仅一处且位于 `runOnce` 的 `while (true)` 之前。微秒级时序窗口改用结构不变量钉住，避免概率性压测的假绿/假红。

**第 14 批新增 1 条（零豁免、自检防假绿）**：

9. **`ProcessOutputDisciplineTest` ✅（2 例）**：全仓源码扫描，禁止生产代码出现 `new String(buf,`（子进程输出按字节块独立解码，多字节字符跨块会劈成 U+FFFD）；自检三处调用点已接上 `ProcessOutputDrain.Head`/`Tail`（Hooks×2 + Cli + TestsPassValidator）。
