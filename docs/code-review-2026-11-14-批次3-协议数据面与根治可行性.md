# 分期分批 Code Review · 第 3 批：协议与数据面 + 两条 P0/P1 挂账的可行性验证

>
> **【挂账状态校准 · 2026-11-14 第 4 批】** 本报告正文的「未修 / 待定 / 挂账」是**当时快照**;当前状态一律以 [OPEN-ITEMS.md](OPEN-ITEMS.md) 为准。已核实的状态变化:
> - §5「四批进度」里第 4 批标「待启动」→ **已过期**:第 4 批已完成
> - §4 的 P0/P1 两条根治项**仍未修**,状态以 OPEN-ITEMS §1 为准
>
> 旧正文原样保留,不作当前态使用。

> 日期：2026-11-14（承接同日第 1、2 批）
> 基线：`f7d6f5e`（第 2 批提交）· 2558 测试全绿 → **2560 全绿**
> 结果：**核实 10 项 → 修 2 项（+2 测试）→ 8 项按纪律挂账**
> 本批特点：**挂账为主**。三路里有两路零代码改动，但把两条最难的根治路径从"推测"变成了"带数据的实测结论"。

---

## 0. 结论速览

| 路 | 任务 | 核实 | 落地 | 挂账 |
|---|---|---|---|---|
| **3A** | P0「8.4 根治」reparent 孤儿孙进程 | 3 方案 | **0** | 3 |
| **3B** | P1「provider 相位 ESC 取消盲区」 | 3 方案 | **0** | 3 |
| **3C** | 协议数据面 + 预防加固 | 4 项 | **2** | 2 |

**净产出只有 2 个小修复**，但这是纪律生效的结果，不是没干活：三个"看起来对"的方案被探针否决，避免了把半成品 P0 修复钉死成"已修"。批次 1 §8.4 的教训在本批被完整执行。

---

## 1. 3A · P0「8.4 根治」——三方案全部挂账

### 1.1 先坐实根因（排除批次 2 已纠正的旧推测）

```
父 cmd 退出 true(104ms) → 孤儿孙按 marker 定位 true、gcAlive=true
taskkill /PID <父> /T /F → exit=128「没有找到进程」
杀树后 gcAlive=true、eof=false（树杀完全没生效）
reader.close() → done=false elapsed=4508ms threadAlive=true   ← 8.4 挂死精确复现
手动 destroyForcibly(孙) 后 → readLine 返回 null、106ms
```

**因果链闭合**：父已死 → `taskkill /T` 失去树根（**不是**中断标志问题）→ 孤儿孙仍持 stdout 写端 → `CloseHandle` 等阻塞中的 `ReadFile` → `reader.close()` 挂死。

诊断还确认三件事：Windows **不更新** `ParentProcessId`（孤儿 ppid 仍是已死的父 pid）；**`conhost.exe` 确实混入**；纯 JDK 对孤儿 `arguments()=[]`、`parent()=EMPTY`、不在 `descendants()` 中 → **纯 `ProcessHandle` 完全无法定位它**。

### 1.2 方案 X（Job Object）：**机制有效，但不落地**

| 探针 | 实测 | 判定 |
|---|---|---|
| X-0 基础 | `CreateJobObjectW`→`OpenProcess`→`Assign=true`→`TerminateJobObject=true`→子进程 0ms 死 | JNA + Job Object 可用 |
| X-1 父存活、孙在 Assign 后 spawn | 孙 `gcInJob=true`，Terminate 后 0ms 死 | 子进程自动继承父 Job |
| **X-2 父死、孙 reparent** | `gcInJvmDescendants=false`（确认 reparent）、**`gcInJob=true`**、Terminate 后 **孙 0ms 死** | ✅ **内核级能杀 reparent 孤儿** |
| X-3 `KILL_ON_JOB_CLOSE` | `SetInformationJobObject(9, size=144)` 成功；`CloseHandle(job)` 后孙 0ms 死 | 句柄关闭即杀也有效 |
| **X-4 生产形态**（`start()` 返回后立刻 CreateJob+Assign，10 轮） | **Assign 成功 9/10、孙被杀 9/10，round1 逃逸** | ⚠️ **90%，非确定性** |

绑定只靠 `OpenProcess(pid)` + `AssignProcessToJobObject`，**stdout/stderr 管道捕获方式一字未改**——所以批次 2 挂账里"需改造启动路径"这句其实过于悲观；但暴露了**两个此前没记录的新障碍**：

1. **`jna` 是 `runtime` scope**：实测把 `import com.sun.jna.Library` 放进 `src/main/java` → `mvn compile` **BUILD FAILURE**（`程序包 com.sun.jna 不存在`）。落地必须改 `pom.xml`（越权），且 `jna-platform` 未下载、核心 jar 不含 `Kernel32`/`WinNT`。
2. **90% 竞态无法在"不改启动路径"下消除**：要 100% 需 `CREATE_SUSPENDED` + `CreateProcessW` 自建管道（`ProcessBuilder` 不支持）。更关键的是，**若用信号文件把时序做成理想态来写"确定性先红后绿测试"，测的是 X-2 而非生产形态 X-4，绿得漂亮却覆盖不到 1/10 逃逸** —— 正是批次 1 §8.4 的同型陷阱。

其他改动面：Job 句柄生命周期是**新状态**，`ProcessTree` 现在是无状态静态工具、被 4 处调用；收进去要改 API 牵动多点，或只在 `StdioTransport` 内嵌形成平行实现；`native` profile 还要补 JNA 反射配置。

### 1.3 方案 Y（CIM 事后枚举）：可靠性不足

- 纯 JDK 按 marker 命中 **0**；CIM 按 `ppid=已死父pid` 匹配 **2 个**（孙 + `conhost.exe` 混入）；`wmic` 在 Win11 **已移除**（`CreateProcess error=2`），只能 `powershell -EncodedCommand`（双引号会被命令行解析破坏，首轮数据因此无效）。
- PID 复用：3 轮 × 400 次分配**未观察到**复用（~27.5 pid/s，3s 窗口约 82 个新 pid），但**不可证明为零**；一旦复用给无关进程，按 ppid 枚举会**误杀它的子进程**。
- 生产里 MCP 子进程的命令行由 `.mcp.json` 的 wrapper 决定，**没有可注入的稳定 marker**；按 ppid 全杀还会误伤 `conhost.exe`、漏杀曾孙。
- 每次 `close()` 起外部 PowerShell（实测 0.6~1.6s）+ 排空 stdout + 新中断语义，改动面不小。

### 1.4 方案 Z（改 `StdioTransport` 侧）：只绕开症状

| 探针 | 数据 | 判定 |
|---|---|---|
| Z-1 彻底不关流 | `close() done=true elapsed=0ms`（不挂） | 但 2/2 轮后 `readThreadAlive=true`、`gcAlive=true`、reader/FD **永久未释放** → 引入永久泄漏，且 P0 危害原封不动 |
| Z-2a 已有阻塞 `readLine` 时调 `available()` | `done=false elapsed=3012ms` | `available()` 也被阻塞读线程持有的 `BufferedInputStream` 锁挡住 → 非阻塞读救不了既有阻塞线程 |
| Z-2c 从一开始用 `available()+read()` 轮询 | 2ms 读到、不阻塞 | 技术上可行，但**要重写 `receiveLine`** 的超时/拼行/字符集/`broken`/EOF 语义，且仍不清理孤儿孙 |
| Z-3 先杀孤儿孙再 `reader.close()` | `eof=true(103ms)`、`close() 0ms` | 坐实：**只要写端关闭，close 就不挂** → 根治方向只能指向 X/Y |

> 严格遵守"不重复批次 1 的 `rawIn.close()` 无效修法"；以上测的是不同思路。Z-1 还会让 `markBrokenAndClose()` 的 Javadoc 契约变成谎言。

### 1.5 3A 决策与交接

**三方案全部挂账，零生产代码改动。** 最准确的交接是：

> **8.4 的根治钥匙已经找到且验证能开锁（Job Object + `TerminateJobObject` / `KILL_ON_JOB_CLOSE`），但还差三样东西才能装上门：`pom.xml` 授权、Job 句柄的生命周期归属、以及 100% 捕获所需的启动路径（或书面接受 90%）。**

下一批前置条件（详见 §4）：扩权 `pom.xml` → 定 Job API 口径与绑定失败降级 → 二选一批准 `CREATE_SUSPENDED` 改造或书面接受 90% → 定"不得用人工时序粉饰竞态"的测试纪律 → 把探针固化进测试工具目录。

---

## 2. 3B · P1「provider 相位 ESC 取消盲区」——三方案全部挂账

### 2.1 关键辨析：为什么 `sendAsync` 不算达标

探针用真实 `HttpServer` + 真实 `HttpClient`，把盲区拆成三种：**(a) 等响应头**、**(b) 响应头已到但首个 `data:` 字节未到**（`readLine` 阻塞）、**(c) 帧间空隙**（`readLine` 阻塞）。

| 方案 | (a) 等响应头 | (b) 首字节未到 | (c) 帧间空隙 |
|---|---|---|---|
| **方案 1** `sendAsync` + `cf.get(50ms)` 轮询 + `cf.cancel(true)` | **P1: 322ms** `CancellationException`，flag=false ✅ | **P2: 2540ms**，正常返回 ❌ | **P3: 2514ms**，等第二帧后才抛 ❌ |
| **方案 2** interrupt provider 相位线程 | E1: 305ms `InterruptedException`，flag=false | E5: 311ms `IOException: InterruptedException`，**flag=true** | — |
| **方案 3** 全面响应式消费 | 改动面远超约束，未评估 | | |

**决定性事实**：`http.send(..., ofInputStream())` 与 `sendAsync` 的 CF 都在**响应头到达**即返回/complete（P2 的 `cf.isDone@ESC=true`）。而真实 SSE 服务端**一定先发响应头、再逐帧写**，所以决策规则点名的"首字节未到"和"帧间空隙"**都发生在取消窗口关闭之后的 `readLine()` 阻塞里**，`cancel(true)` 返回 false、物理上够不着。

> 即便退一步采纳"首字节未到 = 连响应头都没发 (a)"的宽松解读，方案 1 也只修了一个盲区，另两个 `readLine` 盲区一个没动 —— **用部分修复把"已修"的假象钉死，比不修更糟**。两种解读下都应挂账。

### 2.2 方案 2 实测**直接回归 R548**

P4 组合探针：interrupt 打断 `readLine` → 同线程紧接着做 `FileChannel` 落盘（模拟 `catch(IOException) → finishCancelledTurn → session.add`）→ 抛 **`ClosedByInterruptException`**。E9 单独坐实：置中断标志后连 `FileChannel.size()` 都抛。

还有三个断点：等响应头阶段抛的是 `InterruptedException`，而 `AgentLoop` 的 try 只 `catch(CancellationException)` 与 `catch(IOException)` → **无人接**；要修就得加新 catch 分支；异步 interrupt 落在 `session.add` 期间是不可控竞态。等于重新引入批次 2 §4 已明确废止的"取消依赖中断标志"。

### 2.3 方案 3 静态评估

两家 Provider 的 `consumeSse`（~170/~190 行按行解析）全改为 `Flow.Subscriber<ByteBuffer>`，自行处理跨 buffer 的 UTF-8 半帧；`>=300` 的 `readLimited`、`EventStreamGuard`、`IdleGuard.wrap` 全基于 `HttpResponse<InputStream>`（`net/` 越权）；批次 2 §4 锁定的 `same-thread=true` / `DeltaTrackingListener` 无需同步假设会被打破 → 远超"≤2 文件、不动契约"约束。

### 2.4 3B 决策与交接

**全部挂账，零代码改动。** 探针另外留下一条**有效线索**：E6「从外部 `close(response.body())`」→ **307ms** `IOException: closed`、flag=false（干净）。这正是项目里 `IdleGuard` 的现成机制（超时关流）——下一批可评估把 `IdleGuard.wrap` 的"从外部关流"扩展成"取消时关流"，但需先放开 `net/` 文件所有权，并解决 (a)(b)(c) **两套机制叠加**的生命周期管理。

---

## 3. 3C · 协议数据面 + 预防加固（修 2 挂账 2）

| 项 | 核实 | 决策 |
|---|---|---|
| **C1** `rawPost` 全量入堆（第 1 批 8.5） | 仍存在：`ofString` 无上限 + `split(...,-1)` 二次复制；三个契约吃 `HttpResponse<String>` | **挂账**（见下） |
| **C2** OAuthFlow 每次换 token 新建 `HttpClient` 不 close | 仍存在，**真缺陷非取舍** | ✅ **落地** |
| **C3** 只配 `NO_PROXY` 时系统属性代理失效 | 仍存在，但**与既有断言的产品决策冲突** | **挂账** |
| **C4** `getParser`/`legacyParser` 实例字段，依赖"终态永不重开"隐含不变量 | 仍存在，属实 | ✅ **落地** |

### 3.1 C1 挂账的**新硬证据**

`javap` 核对 JDK 21.0.2：`HttpResponse.BodyHandlers` / `BodySubscribers` **根本没有 `limiting(...)`**（探针编译直接 `找不到符号`）。所以"用 JDK 现成 API 在 ≤2 文件内落地"这条分支不成立。

剩余路径要么换 `ofInputStream` 改**三个契约**（超约束），要么自定义限流 `BodyHandler<String>` + 有界读取 helper + unchecked→checked 包装 + 超限语义决策 —— 而项目现成 4 处有界读取都是 `private static` 且**不在本路文件所有权内**，复制一份就是平行实现。应作为**独立专项**：先统一可复用抽象，再一次性收编 `rawPost` 与三个契约。

### 3.2 C3 挂账：不是技术问题是产品决策

探针复现与第 1 批一致：`-Dhttps.proxyHost=...` 时 `getDefault().select(...)` = `[HTTP @ sys-proxy...]`，而 `fromEnvMap({JCC_NO_PROXY:...}).select(...)` = **`[DIRECT]`**。

但 `ProxySettingsTest.unconfiguredSchemeFallsBackToDirect`（`:108-112`）编码的产品决策是**「未在本类配置的 scheme 一律直连」**。题目给的修法（`addr==null` 委托 `getDefault()`）会把它改成"沿用 JVM 默认" —— **测试环境没有系统属性代理，改后断言仍会变绿（假绿），但断言的前提已被改变**。这正是"看起来对就改"的隐蔽形态。

需产品拍板：JCC_* 环境变量是**完全接管**代理决策（现状），还是**只覆盖显式配置的 scheme、其余沿用 JVM 默认**？若选后者，必须先改既有测试语义（本批硬约束不允许）。

### 3.3 C2 落地：OAuthFlow HttpClient 复用

- 与 `HttpTransport` 的取舍**严格区分**：后者实例数受 MCP 配置条目数限制（**有界**），OAuthFlow 是**按刷新次数无界**（每次一个 selector 线程 + 连接池）。同源但不等价。
- 修法：新增 lazy 嵌套 `HttpHolder` 持有唯一共享 `HttpClient`（代理配置初始化时读一次，与 `HttpTransport` 构造时同口径）。用 Holder 而非直接静态字段，是为了让 `parseChallenge`/`pkcePair`/`authorizeUrl` 这些纯函数**在类加载时不多起一个 selector 线程**，保持类注释准确。两处 `http.send` 改用共享实例，公开签名/异常契约/4 参重载全部未动。
- 新增 `OAuthFlowHttpClientReuseTest`：本地 token server 跑 `exchangeCode` + `refreshToken`，断言共享实例 `assertSame`（防"每次重新赋值静态字段"的伪共享）。

### 3.4 C4 落地：parser 每流局部化

- **关键约束**：`HttpTransportGetStreamTailFlushTest:142` 通过反射读 `getParser` 字段调 `hasPartialFrame()`。**直接删字段会破坏既有测试**（红线）。
- 折中修法：`maybeOpenGetStream` 成功开流时创建**每流局部** `SseFrameParser parser`，`getParser = parser` 只作"当前流解析器"的观察窗（指向同一实例），并把 `parser` 作为参数传进 `drainGetStream(in, parser)`；喂行与 `flushGetStreamTail(parser)` **都不再读实例字段**，串包隐患彻底消除。赋值在 `t.start()` 之前、由 `Thread.start()` 的 happens-before 保证可见性。
- `legacyParser` 保持实例字段并写明理由（LEGACY 一条流跨多次 `receiveLine()`，状态必须跨调用保持，且 `openLegacyStream` 每流重置）；`getStreamUnavailable` 注释补上"终态不再是'不串包'的前提"。
- 新增 `HttpTransportParserPerStreamTest`：断言开流前后 `getParser` 必须是**不同实例**（并先断言 `getIn != null` 排除"开流没成功"的假红）。

### 3.5 先红后绿

| 阶段 | 结果 |
|---|---|
| 红（只加 2 个测试，生产零改动） | `2 run / 2 Failures`，都是 `Failures` 而非 `Errors`（精确断言失败）：`expected: not same but was: SseFrameParser@32a68f4f`、`expected: not <null>` |
| 绿（定向 10 类，含全部直接相关既有测试） | `54 run / 0 Failures`，特别确认 C4 的字段改造**没让反射依赖 `getParser` 的既有测试失效** |
| **全量** | **2560 / 0 / 0 / 4 skipped**，BUILD SUCCESS，`All coverage checks have been met` |

`2560 = 2558 + 2`，数量吻合。

---

## 4. 挂账清单与本批真正的产出

| 项 | 挂账原因 | 下一批前置条件 |
|---|---|---|
| **P0 8.4 根治** | Job Object 机制有效但 `jna` runtime scope 编译失败、90% 竞态、句柄生命周期要改共享抽象 | 扩权 `pom.xml`；定 Job API 与绑定失败降级；批准 `CREATE_SUSPENDED` 改造或书面接受 90%；定"不得用人工时序粉饰竞态"的测试纪律；固化探针 |
| **P1 provider 取消盲区** | `sendAsync` 窗口在响应头到达即关闭（P2/P3 硬数据）；`interrupt` 回归 R548；响应式消费超约束 | 放开 `net/` 所有权以复用 `IdleGuard` 的"外部关流"；评估 (a)(b)(c) 两套机制叠加；补 (b)(c) 两类真实零帧/帧间回归；保持"取消不依赖中断标志" |
| **C1 `rawPost` 限流** | JDK 21 无 `BodyHandlers.limiting`；改三个契约或新造平行抽象 | 独立专项：先统一可复用的有上限流式 BodyHandler，再收编三契约 |
| **C3 `NO_PROXY` 组合** | 与 `unconfiguredSchemeFallsBackToDirect` 的产品决策冲突（改后测试会假绿） | 产品拍板"完全接管 vs 沿用 JVM 默认"；若选后者需批准改既有测试语义 |
| C4 之外的预防项 | `SseFrameParser` 不剥离 `\r`（生产两条喂行路径都先吃掉，当前不可达）、批次 1 遗留 `P3-10` | 低优先，随第 4 批文档轮一并处理 |

**本批的价值不在"修了 2 个小项"，而在**：
1. 把两个最难的根治路径（Job Object、`sendAsync`）从**推测**变成**带数据的实测结论**，并各查实 2 个此前未记录的落地障碍；
2. 用 P2/P3 的 2540/2514ms、P4 的 `ClosedByInterruptException`、X-4 的 9/10，阻止了 **3 个半成品修复**被写成"已修"；
3. C3 发现"修法会让既有测试**假绿**"这一隐蔽形态，转为产品决策而非技术修补。

---

## 5. 四批进度与第 4 批预告

| 批次 | 范围 | 测试 | 状态 |
|---|---|---|---|
| 1 | 挂账核实 + 路径边界 | 2526 → 2544 | ✅ `299f580` |
| 2 | 并发与生命周期 | 2544 → 2558 | ✅ `f7d6f5e` |
| **3** | **协议数据面 + 两条 P0/P1 可行性** | **2558 → 2560** | ✅ 本报告 |
| 4 | 交互层 + 文档口径一致性 + 挂账决策收口 | — | 待启动 |

第 4 批建议：**交互层与文档一致性**（TUI/CLI 的命令面、README/SRS/ADR 三处状态行、8 份审查报告的挂账状态是否过期），并顺带把本批 C1/C3 的**产品决策点**整理成一页给齐工拍板。P0/P1 两条根治项建议**单独立项**，不要塞进文档轮。

---

## 6. 验证

```bash
cd C:/Users/ASUS/Desktop/code/j-claude-code
JAVA_HOME=D:/software/jdk-21.0.2 /c/tools/apache-maven-3.9.9/bin/mvn -B test
# → Tests run: 2560, Failures: 0, Errors: 0, Skipped: 4
# → BUILD SUCCESS · All coverage checks have been met
```

自检 gate：2 个生产文件（`HttpTransport +28/-6`、`OAuthFlow +25/-8`）+ 2 个新测试文件，**测试删除行 0**。3A/3B 零代码改动，工作区在它们交付时均确认干净。
