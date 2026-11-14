# 分期分批 Code Review · 第 2 批：并发与生命周期

>
> **【挂账状态校准 · 2026-11-14 第 4 批】** 本报告正文的「未修 / 待定 / 挂账」是**当时快照**;当前状态一律以 [OPEN-ITEMS.md](OPEN-ITEMS.md) 为准。已核实的状态变化:
> - §0「四批定位」进度表里第 3/4 批标「待启动」→ **已过期**:批次 3/4 均已完成(`9c2be44` / 第 4 批)
>
> 旧正文原样保留,不作当前态使用。

> 日期：2026-11-14（承接同日第 1 批）
> 基线：`299f580`（第 1 批提交）· **2526 → 2544**（第 1 批）→ **2558**（本批）
> 方法：**三路只读审查（探针实测）→ 筛选 → 三路并行修复（先红后绿）→ 全量验证**
> 结果：核实 3 个风险面 → 发现 12 项 → **修 7 项**；**2 个高价值项按纪律挂账到第 3 批**

---

## 0. 本批在整个分期中的位置

| 批次 | 范围 | 状态 |
|---|---|---|
| 第 1 批 | 已有报告挂账核实 + 路径边界不变量 | ✅ `299f580` |
| **第 2 批** | **并发与生命周期**（进程树 / 取消链路 / SSE 流 / 共享状态） | ✅ 本报告 |
| 第 3 批 | 协议与数据面 + 本批挂账的高难度项 | 待启动 |
| 第 4 批 | 交互层 + 文档口径一致性 | 待启动 |

第 1 批留下的两条挂账正是本批的入口：**8.4**（`StdioTransport.close()` 挂起，根治需杀 reparent 孤儿孙进程）与 **DeltaTrackingListener 语义**。

**方法纪律**（沿用第 1 批）：审查阶段**只读**，所有并发结论必须探针实测；修复阶段**先红后绿**（先只加测试、确认精确失败，再改生产代码）；**不建议、更不实施未经验证的修法**。

---

## 1. 三路只读审查的发现

### 1.1 A 路 · 进程树与子进程生命周期

| 严重度 | 发现 | 实测证据 |
|---|---|---|
| **P0** | `ProcessTree.killTree` 对 **reparent 孤儿孙进程完全无效** | 父存活时 `taskkill /T /F` exit=0 能树杀；**父已死时 exit=128「没有找到进程」**。8.4 挂死精确复现在 `StdioTransport.java:242` |
| **P0** | 8.4 挂死被**第 1 批的 8.2 修复放大**到超时/中断出口，并锁死 `synchronized` 通道 | 探针 P0~P8 共 8 组 |
| **P1** | `Hooks.runShell:411-413` **取消路径零清理** | 残留 1 个子进程 + jcmd dump 里 3 条虚拟线程仍存活 |

**反直觉澄清（纠正第 1 批的一个推测）**：第 1 批报告曾推测「中断标志导致树杀不完整」是 8.4 主因，实测**不是**——`waitFor` 0ms 抛后 `taskkill` 仍在后台完成树杀（900ms 后孙进程 `<gone>`）。真正主因是**父进程先死后 `taskkill /T` 失去树根**。另外 `receiveLine` 的 EOF/IOException 出口不共用清理是**正确设计**，不是漏掉的第四条出口。

### 1.2 B 路 · 取消链路与 AgentLoop 线程池

| 严重度 | 发现 | 实测证据 |
|---|---|---|
| **P1** | **ESC 取消盲区**：provider 相位只置 `cancelRequested`、不投递中断；`isCancelled()` 只在每行 `readLine()` **成功返回后**检查。等响应头（默认 10 分钟）/ 帧间空闲（2 分钟）期间按 ESC 完全无效 | 真实 HttpServer + SSE：`slow-first-byte` ESC 后 2749ms、`gap-between-frames` 2701ms；健康对照 `continuous-frames` 66ms |
| **P1** | **取消后重试链与成功路径都不检查 `cancelRequested`** → ESC 可被**完全忽略** | `cancel+Connection reset`：仍发满 3 次请求、3336ms、抛错而非 cancelled；`cancel+stream success`：返回 `end_turn finalText=OK` |
| **P2** | `runOnce(listener=null)` 时取消轮询链路整个消失 | 同一 server/ESC，传 null → `stopReason=null`；传非 null → `cancelled` |
| **P2** | `GoalRunner` `while`/收尾 **volatile 双读**残留 TOCTOU（R537 只修了循环体） | 同形压测 5000 万次稳定数十万次 NPE（三次 536895 / 272081 / 741670）；**单读快照对照归零** |
| **P2** | `Fullscreen.close()` 不中断 `goalDriver` | `close()` 后 `goalDriver.isAlive=true`、`interrupts=0`，而 worker 收到 1 次 |
| P3 | `:503` 无条件清零吞掉 turn 边界到达的取消；并行批 `Future.get()` 无独立超时 | 同形模式 1000/1000 吞掉；线程栈停在 `FutureTask.awaitDone` |

### 1.3 C 路 · SSE 流生命周期与共享状态

| 严重度 | 发现 | 实测证据 |
|---|---|---|
| **P2** | **GET 下行流异常出口跳过 `getParser.flush()`** → 流尾半帧静默丢失。第 1 批的 8.3（接 `IdleGuard`）修好了"卡住不挂死"，却在这条新出口上丢了尾帧 | 同一半帧：`eof` 出口收到 `tools/list_changed`；`idle`/`close` 出口 `dataLines` 仍为 1、`pollPush()` 为 null；**异常出口补一次 flush 能救回** |
| **P2** | `Timeouts` connect/response 的 `0` 直达 `Duration` → 构造期崩溃 | `JCC_API_CONNECT_TIMEOUT_MS=0` → `HttpTransport` 构造抛 `Invalid duration: PT0S`；影响 8+4 个调用点。与类注释「不因配错而崩」矛盾 |
| P3 | idle/stdio 超大值（`Long.MAX_VALUE`）无上限，空闲看门狗永不触发 | 30 条流不 close：idle=200 时 30/30 回收；idle=MAX 时 **30/30 永久滞留**、底层流 0 次关闭 |

---

## 2. 修复（7 项，三路并行，全部先红后绿）

| 路 | 项 | 修法 | 新增测试 |
|---|---|---|---|
| **A** | GET 下行流尾帧丢失 | `getParser.flush()` 移到 `finally`，抽 `flushGetStreamTail()` 覆盖全部收尾出口；处理 `close()` 中断位与 `put` 的竞态（临时消费中断、`finally` 恢复）；修正 `:453` 注释漂移 | 3 例：`eof` / `idle` / `close` 三种出口都能 `pollPush()` 到半帧 |
| **A** | `Timeouts` 0 值崩溃 | `positiveOrDef` 单一来源；`readEnvFrom` 按 `DURATION_KEYS` 分档（connect/response 归一回默认，idle/stdio 保留 0=禁用）；修订 `TimeoutsTest` 注释口径防止语义外推 | 4 例边界矩阵（0 / 负 / 非法 / 正数 / 禁用语义） |
| **B** | 取消后重试/成功路径忽略 ESC | `catch (IOException)` 开头 + `turn` 成功后各补一次 `cancelRequested` 判定，统一走 `finishCancelledTurn` | 2 例：取消+429 不再发第二次请求、取消+成功不返回 `end_turn` |
| **B** | `listener=null` 断链 | `runOnce` 始终构造 `DeltaTrackingListener`（delegate 可为 noop），解耦"取消轮询"与"UI 增量" | 1 例：`runOnce(..., null)` ESC 仍以 `cancelled` 收口 |
| **B** | `GoalRunner` 双读 TOCTOU | `:141`/`:161` 改单读快照，与 R537 已验证的 `g` 同口径 | 1 例：20 万次并发翻转 `goal`，裸线程异常自接住 |
| **B** | `close()` 漏 `goalDriver` | 一并 `loop.cancelCurrentTurn()` + `interrupt()` + 有界 `join(2000)`，与 worker 同口径 | 1 例：注入驱动线程后断言收到中断与收口 |
| **C** | `Hooks` 取消路径零清理 | 把 `p` 与 3 个线程引用提到 try 外；抽**唯一** `abortAndCleanup(...)`（树杀 + 断写端 + 有界 join + 恢复中断），**取消与超时两条出口共用** | 2 例：`ProcessHandle` 有界轮询确定性观测残留进程、源码级纪律断言"两条分支只调一个清理方法" |

### 2.1 「同一个事实两张表」再次出现

本批两次撞上同一种根因：

- **C 路**：`Hooks` 超时分支内联 5 步清理，取消分支只有 `interrupt()+return`，而且资源困在 try 块内、catch **物理上够不着**。
- **B 路**：`cancelRequested` 在 provider 相位有消费者、在重试链和成功路径没有。

两处修法都是**统一出口**而非再补一份平行实现——这正是第 1 批 §8.2 的教训被推广到本批。

### 2.2 一处产品语义被明确定义

成功路径取消时 `turn` 已完整产出，怎么办？B 路定为：**取消意图成立即生效，与 provider 是否吐完无关**；按"部分输出保留"口径复用 `finishCancelledTurn`，停因 `cancelled`，不返回完整答复、不继续工具轮、不计失败。理由：若隐式忽略，残留标志会被下一轮 `:503` 无条件清零、无痕消失，且三个相位各有出口会让上层（headless 退出码 / TUI 状态）无法一致识别"用户停过"。已写进 `AgentLoop.java:576-585` 中文注释与 `@return` Javadoc。

### 2.3 先红后绿实测

| 路 | 红（只加测试） | 绿 | 全量 |
|---|---|---|---|
| A | 11 run / **3 Failures**（精确命中 idle/close 丢帧、PT0S） | 11 / 0 | 2551 |
| B | 42 run / **5 Failures**（5 个全是新用例，37 既有全绿） | 42 / 0 | 2556 |
| C | 2 run / **2 Failures**（"残留 2 个后代进程 pid=[27380, 6648]" + "缺共用 abortAndCleanup"） | 16 / 0 | **2558** |

`2558 = 2544（第 1 批） + 7（A） + 5（B） + 2（C）`，数量吻合；4 个 skipped 与基线一致；`All coverage checks have been met`。

---

## 3. 按纪律挂账、本批**不修**的项

> 第 1 批教训：报告建议的修法实测无效却被照做，等于用无效实现把错误结论钉死。以下两项**方案未验证或改动面过大**，如实挂账。

### 3.1 【P0】8.4 根治：`ProcessTree` 对 reparent 孤儿孙进程

- 现成手段实测：`taskkill /T /F` **父死即失效**（exit=128）。
- CIM 按 `ParentProcessId` 事后枚举 + 逐个杀**实测可行**，但会混入 `conhost.exe`、有 PID 复用风险。
- **Job Object 是唯一内核级根治**，但要改造启动路径，**本批未实测**。
- 处置：挂第 3 批，**先补 reparent 场景的先红后绿测试再动实现**。

### 3.2 【P1】provider 相位取消盲区（等响应头 / 帧间空窗）

- 需把取消检查从"每帧之后"前移到阻塞等待之外：`sendAsync` + `CompletableFuture` 取消，或为 provider 相位提供独立中断目标。
- 改动面横跨两家 Provider + `ChatProvider` 契约，**且必须补"首字节未到时 ESC 百毫秒级返回"的回归**（现有 `TurnCancelTest` 的假 provider 恰好只覆盖"有帧"路径）。
- 处置：挂第 3 批。**注意本批已修的是它的放大器**（重试/成功路径不检查取消），两处需最终一起验证。

### 3.3 其余 P3 / 预防项（一并挂账）

- `Timeouts` idle/stdio 超大值无上限（F3）；
- `AgentLoop:503` 无条件清零吞取消、并行批 `Future.get()` 无独立超时（后者主要是**已声明取舍**，不宜推翻 R492）；
- `getParser`/`legacyParser` 是实例字段，"不串包"依赖「`getStreamUnavailable` 终态永不重开」这一**隐含不变量**，建议改为每流局部变量或写成显式纪律测试；
- `SseFrameParser` 不剥离行尾 `\r`（生产两条喂行路径都先吃掉 `\r`，**当前不可达**）；
- 第 1 批遗留：8.5（`rawPost` 全量入堆）、P3-9（OAuthFlow HttpClient）、P3-10（只配 NO_PROXY 时系统属性代理失效）。

---

## 4. 确认健康的部分（第 3 批不必重复查）

三路审查共验证了大量机制，**这些不是缺陷**，写在这里防止下批重复劳动：

- **取消不依赖中断标志**：`cancelRequested` 与 `toolPhaseThread` 均 volatile，`Thread.interrupted()` 消费点齐全；R548 的「中断毒化」P0 修复在当前 HEAD **仍有效**（`AgentLoopToolPhaseCancelTest` 3 例全绿）。
- **R492 有界关闭有效**：ESC 后 3016/3021ms 收口、3/3 挂死工具收到 `shutdownNow` 中断、剩余槽位回填完整。
- **`DeltaTrackingListener` 无需同步**：两家 Provider 同步 `http.send` + 调用线程内 `consumeSse`，实测 `same-thread=true`；`isCancelled()` 走 volatile。「已产出 delta 不重试」是注释锁定的产品取舍。
- **`Fullscreen` worker 单例与 `busy` 复位**：`finally` 覆盖所有出口；`state.busy` 非 volatile 但由 `dirty` + 渲染锁兜住，20 万次无锁读 0 陈旧值。
- **`IdleGuard` 看门狗**：正常 close 后确实退出（底层 close 恰 1 次）；超时与 `wasIdleClosed()` **无竞态**（先 mark 后 close，12 次连续验证 0 次 false）；5 个 wrap 调用点**全部 close**，当前无真实泄漏。
- **`SseFrameParser`**：`flush()` 幂等、多行 `data:` 拼接正确、三条 SSE 路径无跨流复用。
- **共享状态零丢失更新**：`UsageTracker` 64 线程 × 2000 次 = 128000 精确；`TodoStore`/`ToolRegistry`/`Session`/`HeadlessOutput` 均在锁内且有不可变快照；`JsonRpcClient.call` 整体 `synchronized`。
- **`HeadlessHttpServer`**：`start()` 重入保护、1MB body 上限、锁粒度分离均正确；**它没有广播队列/订阅者集合**（每个 `/run` 是一次性 SSE），下批别按"广播队列泄漏"假设复核。
- **既有测试未被削弱**：4 个被修改的既有测试文件 `+76/-0`、`+125/-0`、`+75/-0`、`+6/-1`；唯一删除行是 `TimeoutsTest` 的**注释口径修正**（把 "0 = 禁用" 限定在 idle/stdio），断言未变。

---

## 5. 第 3 批预告

1. **接手本批两条挂账**：8.4 根治（Job Object / CIM，先补 reparent 测试）+ provider 相位取消盲区（异步 send）。
2. **协议与数据面**：8.5 `rawPost` 限流 BodyHandler（牵动 `probeAndSend`/`handleResponse`/`doLegacyPost` 三个契约）、OAuthFlow HttpClient、ProxySettings 系统属性组合。
3. **预防性加固**：把"SSE parser 每流局部化"与"getStreamUnavailable 终态不重开"写成显式不变量。

---

## 6. 验证命令

```bash
cd C:/Users/ASUS/Desktop/code/j-claude-code
JAVA_HOME=D:/software/jdk-21.0.2 /c/tools/apache-maven-3.9.9/bin/mvn -B test
# → Tests run: 2558, Failures: 0, Errors: 0, Skipped: 4
# → BUILD SUCCESS · All coverage checks have been met
```

> 工具链已迁移（`F:/environment/*` 不存在）：JDK `D:/software/jdk-21.0.2`、Maven `C:/tools/apache-maven-3.9.9`。
