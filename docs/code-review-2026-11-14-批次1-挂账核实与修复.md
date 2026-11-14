# 分期分批 Code Review · 第 1 批：挂账核实与修复

>
> **【挂账状态校准 · 2026-11-14 第 4 批】** 本报告正文的「未修 / 待定 / 挂账」是**当时快照**;当前状态一律以 [OPEN-ITEMS.md](OPEN-ITEMS.md) 为准。已核实的状态变化:
> - §1「四批划分」进度表里第 2/3/4 批标「待启动」→ **已过期**:批次 2/3/4 均已完成(`f7d6f5e` / `9c2be44` / 第 4 批)
>
> 旧正文原样保留,不作当前态使用。

> 日期：2026-11-14
> 基线：`6515568`（R548）· 分支 `master`
> 入口：`docs/代码审查报告-2026-11-07.md`（含 §6/§7 P2/P3 与 §8 MCP/net 子代理审查）
> 结果：**核实 21 项挂账 → 修 10 项 + 3 项判定已修（报告口径过期）+ 其余挂账/不改**；测试 **2526 → 2544 全绿**

---

## 0. 为什么先做"挂账核实"而不是再开新战场

项目已积累 **8 份审查报告**，最近一份（2026-11-07 / R548）留下了明确的 P2/P3 挂账与"待作者拍板"项。
直接开新范围有两个风险：

1. **重复劳动**：R544~R548 已连修多轮，部分挂账其实已经修好，但报告正文仍写着"未修"。
2. **修错东西**：报告 §6.2 专门记录过一次失败——拿"`FileStateCache` 大小写"这个**错误结论**去修一个**本来正确**的实现，反而会引入回归。

所以本批的**唯一铁律**是：

> **先用「源码核对 + 可运行探针 + 先红后绿测试」证明缺陷在当前 HEAD 仍存在，才允许修。**
> 已修好的标记「已修」并给证据；**绝不修不存在的缺陷**。

这条铁律在本批抓出了 3 项"报告说未修、实际已修"，也促成 A 路**主动撤回**一条无效修法。

---

## 1. 四批划分与本批位置

| 批次 | 范围 | 风险面 | 状态 |
|---|---|---|---|
| **第 1 批** | 已有报告的挂账项 + 路径边界不变量 | 跨包（追欠账） | ✅ 本报告 |
| 第 2 批 | 并发与生命周期（线程池/锁/中断/SSE 流/进程树） | 高（难复现、影响面大） | 待启动 |
| 第 3 批 | 协议与数据面（LLM/MCP/headless/序列化/预算） | 中高 | 待启动 |
| 第 4 批 | 交互层 + 文档口径一致性（TUI/CLI/README/SRS/ADR） | 低 | 待启动 |

分批原则：**按"风险面"而非"包"切**。同一风险面跨多个包（如路径边界横跨 tool/cli/prompt），
按包切会漏；按风险面切才能一次收口一种失败模式。

---

## 2. A 路：`mcp/` + `net/`（§8 子代理审查的 10 项）

### 2.1 逐条结论

| # | 挂账项 | 核实结论 | 处置 |
|---|---|---|---|
| 8.1 | `maybeOpenGetStream` 构建步骤在 `try` 外 | 仍存在 | ✅ 已修 |
| 8.2 | `StdioTransport.receiveLine` 中断分支不标记失效 | 仍存在 | ✅ 已修 |
| 8.3 | GET 下行流无空闲超时 | 仍存在 | ✅ 已修 |
| 8.4 | `StdioTransport.close()` 抢 `BufferedReader` 锁 | 仍存在 | ⚠️ **修法实测无效，已撤回** |
| 8.5 | `ofString` 全量入堆 / `split` 复制 / `truncate` 只作用报错 | 仍存在 | 📌 挂账（改动面超本批） |
| 8.6 | POST SSE 旁路消息被丢弃（`tools/list_changed` 在 POST 模式永不触发） | 仍存在 | ✅ 已修（带边界） |
| 8.7 | POST SSE 循环结束无 `parser.flush()` | 仍存在 | ✅ 已修 |
| 8.8 | `NO_PROXY` 只认精确名 / `.后缀` / `*` | 仍存在 | ✅ 已修 |
| P3-9 | `OAuthFlow` 每次新建 `HttpClient` 不 close | 仍存在 | 📌 P3 挂账 |
| P3-10 | 只配 `NO_PROXY` 时系统属性代理失效 | 仍存在 | 📌 P3 挂账 |

> **R544~R548 一条都没修掉**，但有三处"相邻修复造成的假象"容易被误读为已修：8.1 曾被 R543 的
> `catch (InterruptedException)` 和 R512 的 `drainGetStream` finally 掩盖；8.3 的 `IdleGuard` 已在
> llm/WebFetch/WebSearch 四处接线，**唯独 MCP GET 下行流没接**；8.7 的 `SseFrameParser.flush()`
> 其实 R491 就有了，但类注释仍写着"本类没有 flush() 方法"。

### 2.2 修复要点

- **8.1**：把 `HttpRequest.Builder` 构建 + `injectAuth` + `send` 全部移入 `try`，让既有 `catch (Exception)`
  的降级语义真正覆盖；去掉方法上已不成立的 `throws IOException`。
- **8.2**：新增 `markBrokenAndClose()`，让**中断与超时两条读失败出口共用同一路径**（这正是本条被漏掉的原因：
  同一个事实写了两张表，只改了一张）。
  → 修复中还发现一个**真实挂起**：直接照搬超时分支会引入回归——`close()` 里 `ProcessTree.taskkill` 的
  `waitFor(5s)` 在中断标志置位时立即抛 `InterruptedException`，树杀不完整 → 孙进程仍持管道 → `reader.close()`
  抢锁永久挂起（实测 >12s）。故 `markBrokenAndClose()` 临时消费中断位、`finally` 原样恢复。
- **8.3**：`IdleGuard.wrap(resp.body(), Timeouts.idleMillis())` —— 复用已有抽象，**不新增平行实现**。
- **8.6**：新增 `dispatchSseEvent(...)`，非本 id 消息 `pushQueue.offer(...)`。
  **有意边界**：仅当无活跃 GET 下行流时入队。两路都入队会重复并打乱既有顺序断言
  （`HttpTransportIntegrationTest.getStreamReceivesServerPushIntoQueue`）——按"不改既有测试"原则保留现状，
  报告诉求的"POST 模式永不触发"已覆盖。
- **8.7**：循环后显式 `parser.flush()`；同步修正 `SseFrameParser` 类注释（它声称"没有 flush()"，与实现漂移）。
- **8.8**：新增三参 `bypasses(host, port, noProxy)`，支持 `*.` 前缀、`host:port`、IPv4/IPv6 CIDR；
  CIDR 只对 IP 字面量比较，**绝不触发 DNS**。两参版委托，既有调用点语义不变。

### 2.3 【重要】8.4 的修法被实测推翻并撤回

报告建议"与 `HttpTransport` 同口径：只关底层流"。实现后探针发现 `rawIn.close()` 挂死在
`FileDescriptor.close0(Native)`。

**对照实验**（用 `git show HEAD:` 编译原版到独立目录，构造"直接子进程已退出、孤儿孙进程仍持 stdout 写端"场景）：

| 版本 | 外部 `close()` 结果 |
|---|---|
| 修复版（`rawIn.close()`） | `done=false elapsed=4004ms closerAlive=true` |
| HEAD 原版（`reader.close()`） | `done=false elapsed=4002ms closerAlive=true` |

**两版都挂** → 该修法不能解决 8.4，遂**撤回改动、恢复原实现、删除钉住无效实现的纪律测试**。

根因差异：`HttpTransport` 的"只关底层流"成立，是因为底层是 **HttpClient 响应流**（close 向响应队列注入 EOF、
不等待）；stdio 是 **Windows 原生管道**，`CloseHandle` 会等待阻塞中的 `ReadFile`。**两者语义不同，不能照搬。**
根治需让 `ProcessTree.killTree` 杀掉被 reparent 的孤儿孙进程——超出本批范围，转入第 2 批（并发与生命周期）。

> 这条是本批最有价值的产出：如果保留那个"看起来对"的改动 + 一条源码扫描测试，就等于**用一个无效实现
> 把错误结论钉死**，下一个人再也不会碰它。这与报告 §6.2 记录的是同一种失败模式。

---

## 3. B 路：`tool/` / `loop/` / `session/` / `tui/` / `llm/`（§6/§7 的 11 项）

### 3.1 逐条结论

| # | 挂账项 | 核实结论 | 处置 |
|---|---|---|---|
| 6.1 | `PathBoundaryDisciplineTest` 豁免用行号钉 | **已修** | R548 已改为"文件+规范化代码片段" |
| 6.3 | `atomicReplace` 临时残留落在用户项目目录、无人清理 | 仍存在 | ✅ 已修 |
| 6.4 | `BashTool` 输出预算双重口径，`DEFAULT_MAX_CHARS` 调小会让预算归零 | 仍存在 | ✅ 已修 |
| 6.5 | `Hooks.runShell` 超时路径 `stdinWriter` 未强制断开 | 仍存在 | ✅ 已修 |
| 6.6 | `ProcessTree.killTree` 把 `descendants()` 的**未保证顺序**当"已保证"论证 | 仍存在 | ✅ 仅改注释 |
| 6.7 | `WebFetchTool` 重定向末跳落到通用 `HTTP 3xx` | **已修** | R548(P3) 已单独报"重定向次数超限" |
| 6.8 | `Checkpoints` 只按个数裁剪，无单 blob / 总体积上限 | 仍存在 | ✅ 已修 |
| 7.1 | Windows 下 `cat`/`grep`/`diff` 命中的是 PowerShell 别名 | 仍存在 | ✅ 仅补注释前提 |
| 7.2 | POSIX `sh -lc` 会加载用户 profile（副作用未说明） | 仍存在 | ✅ 仅补注释 |
| 7.3 | `Hooks` 每次匹配都 `Pattern.compile` + 无告警去重 | **已修** | 已按 matcher 缓存 + `WARNED_MATCHERS` 负缓存 |
| 7.5 | `Session.projectKey` 可读前缀只留末尾 40 字符，中文路径几乎全下划线 | 仍存在 | 📌 P3 挂账 |
| 7.6 | `WebFetchTool.decodeEntities` 的 `indexOf(';')` 无搜索窗口 → O(n²) | **已修** | 已限 `i + 11` 窗口 |

> **本批最重要的元发现**：`6.1 / 6.7 / 7.3 / 7.6` 四项在报告里标着"未修"，实际**都已经修好了**。
> 如果照着报告去"修"，轻则浪费，重则像 §6.2 那样改坏一个正确实现。**报告正文的"未修"状态会过期，
> 下次接手必须重新核实——这也是本报告存在的意义。**

### 3.2 修复要点

- **6.3 `PathSafety`**：新增 `cleanupStaleTempSiblings`，写入成功后扫同目录、**只删本仓命名模式的
  `<名>.<pid>-<nanoTime>.tmp` 且超过 10 分钟**的残留（`OWN_TMP_NAME` 是严格正则，不碰用户文件；
  阈值与 `SessionJanitor` 新鲜度窗口同口径）。
- **6.4 `BashTool`**：抽出 `outputBudget(maxChars, contentLen, footerLen)`，下界 `MIN_OUTPUT_BUDGET = 1024`。
  即使 `DEFAULT_MAX_CHARS` 被调小到不足头部开销，也保证**至少留 1KB stdout**，不会只剩 footer。
- **6.5 `Hooks`**：超时路径主线程显式 `p.getOutputStream().close()`，断开仍被复制的写端，避免虚拟线程累积泄漏。
- **6.8 `Checkpoints`**：`MAX_BLOB_BYTES = 10MB`（超限文件不进检查点，与"尽力而为"定位一致）+
  `MAX_TOTAL_BYTES = 200MB`（按总字节裁剪最旧，而非只按 `MAX_KEEP` 个数）；两者可经包私有构造器注入以便测试。
- **6.6 / 7.1 / 7.2**：只改注释——把"未保证的顺序"如实写成"实现依赖 JDK 遍历顺序、由 `destroyForcibly` 兜底"，
  并给只读白名单补上"Windows 上是 PowerShell 别名语义"的前提说明。**不动实现**（改白名单会动既有测试语义）。

---

## 4. 第三路（主审自行）：路径边界不变量是否已收口

结论：**已收口，本批不再改动。**

- `PathBoundaryDisciplineTest` 已存在，且 R548 已按报告建议把豁免键从"文件:行"改为"文件 + 规范化代码片段"，
  解决了"行号漂移导致假红、把排查方向带偏"的问题。
- 全仓扫描后仅 4 处词法 `startsWith`（不含 `PathSafety.isInside` 自身实现），**全部有论证登记**：

| 位置 | 豁免理由（摘自豁免表） |
|---|---|
| `PathSafety:132/135` | 它就是那条出口；退化分支无可 realpath，正常分支两侧都已 `toRealPath` |
| `PermissionGate:1095` | 仅用于扩展候选写法；真正越界裁决由工具内 `isInside` 做 |
| `ProjectContext:92` | 最坏后果是少注入一段提示词，不泄露内容 |
| `Cli:641`（`/export`） | 目标路径来自**用户输入**而非模型；威胁模型不同 |

- `Cli:641` 正是 `code-review-2026-11-07-四批独立复核.md` §6 的"待作者拍板"项。纪律测试已把
  **"若将来 `/export` 支持模型构造路径，必须改回 `isInside`"** 写进豁免理由——作者已完成判断，
  不属于缺陷，本批不动。

---

## 5. 本批改动与验证

### 5.1 改动规模

```
主源码    8 个文件   +530 / -69
测试      2 个既有文件新增方法  + 5 个新测试类
```

| 文件 | 对应条目 |
|---|---|
| `mcp/HttpTransport.java` | 8.1 / 8.3 / 8.6 / 8.7 |
| `mcp/StdioTransport.java` | 8.2 |
| `mcp/SseFrameParser.java` | 8.7（仅类注释纠漂移） |
| `net/ProxySettings.java` | 8.8 |
| `tool/PathSafety.java` | 6.3 |
| `tool/BashTool.java` | 6.4 |
| `tool/Hooks.java` | 6.5 |
| `tool/Checkpoints.java` | 6.8 |
| `tool/PermissionGate.java` / `tool/ShellRunner.java` / `ProcessTree.java` | 7.1 / 7.2 / 6.6（仅注释） |

### 5.2 新增测试（18 例，均"先红后绿"）

- `mcp/HttpTransportGetStreamAuditTest`（5）：8.1 ×2、8.3、8.6、8.7
- `mcp/StdioTransportInterruptAuditTest`（2）：8.2 + close 及时返回回归保护
- `net/ProxySettingsAuditTest`（4）：`*.` 前缀 / CIDR / `host:port` / 既有形态不回归
- `tool/BashToolBudgetTest`：6.4 预算下界
- `tool/HooksStdinWriterAuditTest`：6.5 超时路径断开
- `tool/CheckpointsTest`（+）、`tool/PathSafetyTest`（+）：6.8 双层上限、6.3 残留清理

**先红后绿的证据**：A 路在**未改生产代码**时先跑新用例 → `12 run / 10 Failures / 1 Error / 1 Pass`，
逐条精确命中目标缺陷（无"零命中式假绿"）；修复后全绿。

### 5.3 测试结果

```
JAVA_HOME=D:/software/jdk-21.0.2 /c/tools/apache-maven-3.9.9/bin/mvn -B test
→ Tests run: 2544, Failures: 0, Errors: 0, Skipped: 4
→ BUILD SUCCESS（1:01 min）
→ Jacoco: All coverage checks have been met.
```

2526（基线）+ 11（A 路）+ 7（B 路）= **2544**，数量吻合；4 个 skipped 与基线一致。

> **环境变更提示**：本机工具链已从 `F:/environment/*` 迁到
> **JDK `D:/software/jdk-21.0.2` + Maven `C:/tools/apache-maven-3.9.9`**（`F:` 盘已改作资料盘）。
> 旧路径的构建命令会直接报 `No such file or directory`。

---

## 6. 遗留与后续批次

### 6.1 本批挂账（确认仍存在，未修）

| 项 | 原因 | 建议归属 |
|---|---|---|
| 8.4 `StdioTransport.close()` 挂起 | 修法实测无效已撤回；根治需杀 reparent 的孤儿孙进程（`ProcessTree`） | **第 2 批**（并发与生命周期） |
| 8.5 `ofString` 无上限 / `split` 双份 | 需把 `rawPost` 改为有上限的流式 `BodyHandler`，牵动 `probeAndSend`/`handleResponse`/`doLegacyPost` 三个契约 | 第 3 批（协议与数据面） |
| P3-9 `OAuthFlow` HttpClient 未 close | OAuth 全链路未接线，属潜伏 | 第 3 批 |
| P3-10 只配 `NO_PROXY` 时系统属性代理失效 | 涉及"系统属性 + NO_PROXY 组合"的语义决策 | 第 3 批 |
| 7.5 `Session.projectKey` 可读前缀 | P3，仅影响人可读性（中文路径前缀退化为下划线） | 第 4 批 |

### 6.2 第 2 批（建议下一批）范围预告

- 8.4 的根治：`ProcessTree.killTree` 对 reparent 孤儿孙进程的处理（Windows 与 POSIX 分别验证）
- 线程池/中断/取消链路：`ExecutorService` 关停、`toolPhaseThread` 中断传播、`DeltaTrackingListener` 语义
- SSE 与 stdio 的读超时/关闭配对（把本批发现的"两条出口共用一条路径"模式推广检查）

### 6.3 一条流程建议

报告正文的"未修/已修"状态会随轮次过期（本批就抓到 4 项）。建议在每份报告的**开头**加一行
`挂账状态同步于 <commit>`，并在每次修完后只改这一行指向的清单文件，避免正文状态与代码脱节。
若要彻底解决，可把挂账清单收敛成**单一来源**（一份 `OPEN-ITEMS.md`），报告只引用不重述——
这与项目此前"状态行覆盖制"的思路一致。
