# 分期分批 Code Review · 第 8 批：有界读取收口与并发生命周期

> 基线：`216869b`（第 7 批收尾）· **2593 全绿** → 本批 **2617 全绿**（2613 通过 / 4 skipped）· BUILD SUCCESS · JaCoCo 门禁通过
> 工具链：JDK `D:/software/jdk-21.0.2` · Maven `C:/tools/apache-maven-3.9.9`（旧 `F:/environment/*` 已失效）
> 权威挂账：[`OPEN-ITEMS.md`](OPEN-ITEMS.md)（本批已同步到「第 8 批」）。**本报告的「未修 / 已修」是当时快照，当前态一律以 `OPEN-ITEMS.md` 为准。**
> **专家复核校准（2026-11-15）**：本文的 2617 是第 8 批提交时快照；后续专家复核发现并修复 1 个真回归（见 [专家复核报告](code-review-2026-11-15-批次8-专家复核.md) §2.1），专家复核当时为 **2622 例**。
> **2026-11-27 分批回查**：§6 的工具清单变更回调异常已修复。当前验证结果和挂账状态见 [OPEN-ITEMS.md](OPEN-ITEMS.md)。

---

## 0. 本批为什么改范围：先对账，再动手

用户说「继续之前没弄完的吧」时，指向的是「分期分批 Code Review」剩下的批次。`git pull` 后发现**远端已推进到第 7 批收尾**（我上次提交是第 1 批 `299f580`，中间 10 个提交把第 2~7 批全做完了）：

| 批次 | 提交 | 主题 |
|---|---|---|
| 2 | `f7d6f5e` | 并发与生命周期 —— 核实 12 项、修 7 项，2544→2558 |
| 3 | `9c2be44` | 协议数据面 + 两条 P0/P1 根治可行性验证，2558→2560 |
| 4 | `4520a90` | 交互层与文档口径收口，建立 `OPEN-ITEMS.md` 单一挂账来源 |
| 5 | `f0f6aa9` | 挂账清零 + 3 条零豁免纪律测试，2560→2568 |
| 6 | `6c8d821` | Hooks 外层注入专项，2568→2570 |
| 7 | `a93dd4c`…`216869b` | 交接复核 + 两份附录 + 收尾修 3 个缺陷，2587→2593 |

所以本批**没有重做第 2 批**，而是按项目自己的纪律：把 `OPEN-ITEMS.md` 当唯一真相源，做「**第 8 批：剩余可自主收口项**」。这正是对「报告口径会过期」这个反复踩过的坑的应对 —— 第 1 批曾一次性抓到 4 项「报告标未修、实际已修」。

**学习 → 审计 → 实现 → 测试** 的循环在本批的落点：

1. **学习**：读 `OPEN-ITEMS.md`、第 7 批报告附录 A/B、第 2/3 批报告，以及三路独立只读复核报告。
2. **审计**：先核实再下结论（本批有三条口径被实测推翻，见 §5）。
3. **实现**：按「文件不重叠」拆成 A（有界读取）/ B（取消边界）/ C（代理与并发）三路 + 主审自有的一路（SSE 逐行等价）。
4. **测试**：每条缺陷先红后绿；全量 `mvn -B clean test`；自检 gate 确认既有测试 0 删除。

三路只读复核的完整报告留在工作区临时目录（`jcc-b8-a/b/c.md`），关键结论已并入本文与 `OPEN-ITEMS.md`。

---

## 1. 问题总表（位置 / 严重程度 / 修改建议）

| # | 位置 | 严重程度 | 问题 | 修改建议 | 本批状态 |
|---|---|---|---|---|---|
| 8-1 | `net/BoundedBodyHandlers.java` + 5 处 `private static` 有界读取 | **高** | 同一件事 6 份平行实现，溢出钳位只修了 1 份；新增的 `readBounded` 语义与其它 5 份不一致 | 抽出唯一字节级原语 `net/BoundedReads`，各调用点只保留语义层 | ✅ 已修 |
| 8-2 | `mcp/HttpTransport.java:934` `sseBody.split(...,-1)` | 中 | 整份响应体再复制成等大 `String[]`，4MiB 上限只是把损失兜住 | 改 `BufferedReader` 逐行迭代 + 末尾补喂空行（14 组边界探针等价） | ✅ 已修 |
| 8-3 | `llm/ModelDiscovery.java:78`、`mcp/OAuthFlow.java:166,207` | 中 | 裸 `HttpResponse.BodyHandlers.ofString()` 全量入堆，§3.1 已定「超限即抛」却漏了 3 处 | 换装 `BoundedBodyHandlers.ofString()`，类型/异常契约不变 | ✅ 已修 |
| 8-4 | `loop/AgentLoop.java:572`（原报告记 `:503`，已漂移） | 中 | `cancelRequested=false` 在 `while` 内、每工具轮清一次；`:753 检查 → 下轮 :572` 微秒窗口内的 ESC 被抹掉 | 清零移到 `runOnce` 入口，一次用户消息只清一次 | ✅ 已修 |
| 8-5 | `mcp/HttpTransport.java:517-531` `flushGetStreamTail` | **高** | 「队列满 + `close()`」时 `put()` 永久阻塞：中断位被 `Thread.interrupted()` 消费，守护线程到不了 finally 的终态收尾 | 收尾路径改有界 `offer(data, 250ms)`；队列有空位时行为不变 | ✅ 已修 |
| 8-6 | `mcp/McpClient.java:266-269` `drainPush()` | **高** | `while` 无消费上限，推送洪泛时三个同步 RPC 入口全被卡在推送消费里 | 单次加 256 预算，余量留给下一次 RPC 入口 | ✅ 已修 |
| 8-7 | `OPEN-ITEMS.md` / `README.md` / `docs/srs.md` 状态行 | 低 | 头部写第 7 批、§0 写 2593，本批后必然漂移 | 同步到「第 8 批 / 2617 / 8 批分期复审」 | ✅ 已修 |
| 8-8 | `OPEN-ITEMS.md` §1.1 / §1.2 两条 P0/P1 根治专项 | — | 需作者拍板（Job Object 立项、`net/` 所有权、90% 捕获率） | **单独立项，不塞进本批** | ⏸ 继续挂账 |
| 8-9 | `McpClient.drainPush()` 的 `onToolsChanged` 回调 | 低 | 回调抛 `RuntimeException` 会把已成功的 RPC 变成工具调用失败 | 包 `try/catch(RuntimeException)` 打日志，1 文件 + 1 测试 | ⏸ 登记为 §2.16 |

---

## 2. §2.1 真收口：从「6 份平行实现」到「1 个原语 + N 个语义层」

### 2.1 核实结果（先推翻两条旧口径）

第 7 批附录 B 说「新增的 `readBounded` 是**生产零调用**的第 6 个平行实现」。A 路复核 + 我自己的调用点扫描证明**这条不成立**：

```
BoundedBodyHandlers.ofString():142-146
  → mapping(ofInputStream(), in -> readBounded(in, maxBytes, charset))
  → HttpTransport:874 rawPost / :1031 terminateSession
```

`readBounded` 是 `ofString` 的 mapper 实现，生产一直在用。真正的问题是**语义不统一**（超限即抛 vs 静默截断 vs 413 vs 诊断文本），不是「没人用」。按错误口径去「给它加个生产调用点」会白干，这正是先核实的价值。

全仓实测的 6 份实现与语义：

| 位置 | 语义 | 收编后 |
|---|---|---|
| `AnthropicProvider:731` / `OpenAICompatProvider:605` `readLimited` | 静默截断；IO 失败转诊断文本；不关流 | `BoundedReads.readDiagnostic` |
| `WebFetchTool:290` `readLimitedText` | 静默截断；读完关流 | `BoundedReads.readStringAndClose` |
| `WebSearchTool:58` `readCapped` | 截断 + HTML 注释提示（手写 8192 块循环） | `readAtMost` + 调用点拼提示 |
| `HeadlessHttpServer:180` `readBounded` | 超限返回 `null` → HTTP 413（手写 8192 块循环） | `readAtMost` + `capped()` 判 413 |
| `BoundedBodyHandlers:179` `readBounded` | 超限抛 `UncheckedIOException`（marker 在 cause 链） | 委托 `readAtMost`，本类只留「抛」语义 |

### 2.2 落地实现

新增 `src/main/java/dev/jclaudecode/net/BoundedReads.java`，把**字节读取与超限判定**收成唯一出口：

```java
public static CappedBytes readAtMost(InputStream in, long maxBytes) throws IOException {
    if (maxBytes <= 0) throw new IllegalArgumentException(...);
    // 钳位必须在 long 域完成、之后才 +1：否则 Long.MAX_VALUE 先溢出成负数，
    // (int) 得 0，readNBytes(0) 把任何正常响应静默读成空串（批次 7 附录 B 发现 1）
    long effective = Math.min(maxBytes, Integer.MAX_VALUE - 1L);
    int cap = (int) (effective + 1L);
    byte[] bytes = in.readNBytes(cap);
    return new CappedBytes(bytes, bytes.length > maxBytes, maxBytes);
}
```

`CappedBytes` 记录 `bytes / capped / maxBytes`，`payloadLength()` 在超限时去掉那 1 个探测字节，`text()` 不复制数组。三条派生出口：`readStringAndClose`（关流）、`readDiagnostic`（吞 IO 异常转文本）、`payload()`（byte[] 给 413 判定）。

**关键取舍**：统一的是「字节怎么读、超限怎么判」，**不改任何调用点的产品语义**。`§3.1` 已拍板的「超限即抛」只适用于 `rawPost`；错误诊断体、网页抓取、搜索结果、请求体 413 各有各的合理语义，强行统一会破坏既有行为。这与批次 7 附录 B 建议「先给抽象加截断模式」殊途同归，但落在更干净的单一原语上。

### 2.3 `split` 二次复制

`HttpTransport.readSseForResponse` 的 `sseBody.split("\\r\\n|\\r|\\n", -1)` 会把整份字符串再复制成等大数组。改为 `BufferedReader(StringReader)` 逐行喂入。**不显眼的等价性**：`split(...,-1)` 在响应体为空、或以 `\n / \r` 结尾时末尾会多出一个空串，正好给「末尾有换行但没空行」的最后一帧补上帧结束标记；逐行读没有这一项，因此按同一条件显式补喂一次空行。

写了 14 组边界探针（空体、单 `\r`、CRLF、末尾换行、单帧 EOF、多帧、注释行、UTF-8 多字节…）对照两种喂行序列，**0 差异**；再补 7 个真实 `HttpServer` + 真实 `HttpClient` 用例固化（`HttpTransportSseLineIterationTest`）。

### 2.4 防复发

`BoundedReadsDisciplineTest`（5 例，**零豁免**）全仓源码扫描：

- `readNBytes(` 只允许出现在 `net/BoundedReads.java`；
- 禁止第二份 `private static readLimited/readLimitedText/readCapped/readBounded`；
- 禁止 `HttpResponse.BodyHandlers.ofString(`（精确匹配，不误伤 `BoundedBodyHandlers.ofString()`）；
- 禁止 `sseBody.split(`；
- 自带 `scannerActuallyFindsTheTargets` 自检，防止「零命中式假绿」。

---

## 3. §2.3 轮次边界取消（B 路）

### 3.1 核实：挂账成立，但描述要改

`cancelRequested = false` 仍存在，行号已从批次 2 记录的 `:503` 漂到 `:572`。R542 把它提前到 `prepareRequestMessages()` 之前并补了重检，批次 2 又补了 5 层放大器（重试链、成功路径、工具相位、listener 解耦、压缩窗口），**6 层补偿已封住所有长窗口**。

剩余窗口是精确的微秒级时序：`:753` 工具相位检查判 false → ESC 到达 → `while` 回绕 → `:572` 无条件清零 → `:574` 重检读到 false，本轮照常发完整请求。原注释只论证了「`:753` 检查先于 `:572`」，对**检查之后才到达**的取消无能为力。

### 3.2 方案选择（为什么不做 generation 计数）

B 路指出两条**红线**：`FullscreenLifecycleTest:231` 按字段名反射 `getBoolean(loop)`，`TurnCancelTest:87` 断言下一轮 `runOnce` 后标志为 false。generation 计数要改字段名/类型，会让前者直接 `NoSuchFieldException`，后者语义要重写 —— 从 1 文件扩散到 3 文件。

本批采用**方案 A**：只把清零从 `while` 内移到 `runOnce` 入口（1 个生产文件）。各工具轮共享同一个标志，取消会被本轮任一检查点捕获；压缩窗口的重检保留且更强（不再需要「清零后补一次检查」的两段式）。两条红线测试**一行未改、全绿**。

### 3.3 测试取舍

微秒窗口用多线程去撞属概率性用例，CI 上既可能假绿也可能假红。改用**零豁免结构不变量**钉住：`AgentLoopTurnBoundaryCancelDisciplineTest` 断言 `cancelRequested = false` 全仓仅一处、且位于 `runOnce` 的 `while (true)` 之前。修复前精确变红、修复后变绿；行为层由既有 `TurnCancelTest` / `AgentLoopToolPhaseCancelTest` / `FullscreenLifecycleTest` / `AgentLoopTest`（合计 30 例）守住。

---

## 4. 两个并发生命周期缺陷（C 路，先红后绿）

### 4.1 【高】`flushGetStreamTail` 满队列 + `close()` 永久阻塞

`HttpTransport.java:517-531`。缺陷链：server 洪泛推送灌满 256 槽 → 生产者阻塞在 `:473 put` → `close()` 置 `closed` 并 `interrupt()` → catch 恢复中断位 → `finally` 调 `flushGetStreamTail`，该方法先 `Thread.interrupted()` **消费掉**中断位，再用 `put` 面对满队列且无后续消费者 → 永久挂住。后果是 `getStreamUnavailable=true` / `getIn=null` / `in.close()` 全不执行，「下行流已死」终态不变量失效 + daemon 线程残留，与 `:459-465` 的 Javadoc 直接矛盾。

**既有测试为什么漏掉**：`McpPushConsumeTest.closeStopsGetStreamThreadWithin5s` 用零推送（队列空），`HttpTransportGetStreamTailFlushTest.closeExitFlushesTailFrame` 只发 1 条哨兵 + 1 条半帧（队列远未满）。

**修法**：`put` → `pushQueue.offer(data, 250, MILLISECONDS)`。队列有空位时尾帧照常入队（与旧行为逐字一致）；满则最多等 250ms 后放弃并打一行诊断，保证 `finally` 后半段一定执行。此时流已关闭、队列里那 256 条本就无人消费，「丢一条尾帧换终态落地」是正确取舍。

### 4.2 【高】`McpClient.drainPush()` 无界消费饿死 RPC

`McpClient.java:266-269`：`while ((data = transport.pollPush()) != null)` 没有消费上限。GET 守护线程持续用 `put` 填充，若 server 推送快于消费，`pollPush()` 永远非 null，`callTool / readResource / getPrompt` 三个同步入口全部卡在推送消费里。

**修法**：单次消费加 `DRAIN_PUSH_BUDGET = 256`（与队列容量同量级）。正常场景待消费推送远小于它，语义仍是「一次清空」；超出的留给下一次 RPC 入口，不改 notes/42 D1 的「call() 前轮询」模型，也不把非阻塞改成阻塞等待。

### 4.3 先红后绿证据

两个新测试类都用「无限供给 + `Future.get(2s)`」构造确定性缺陷，供给端用 `stop` 标志在 `finally` 收口，不留失控线程：

```
修复前：
  HttpTransportTailFlushFullQueueTest.tailFlushIsBoundedWhenPushQueueIsFull → TimeoutException
  McpClientDrainPushBudgetTest.drainPushReturnsBoundedlyUnderUnboundedPushFlood → TimeoutException
  Tests run: 4, Errors: 2   ← 精确变红

修复后（含 6 个回归类）：
  HttpTransportGetStreamAuditTest 5 / HttpTransportGetStreamTailFlushTest 3 /
  HttpTransportTailFlushFullQueueTest 2 / McpClientDrainPushBudgetTest 2 /
  McpPushConsumeTest 5 / SseTailFlushIntegrationTest 1  → 18 例全绿
```

另有 `tailFrameIsStillDeliveredWhenQueueHasRoom` 守住「队列有空位时尾帧不能丢」，`finitePushBurstIsFullyConsumedAcrossTwoDrainCalls` 守住「预算不吞消息（300 条分两次消费完）」。

---

## 5. 口径更正（三条，均写入 `OPEN-ITEMS.md`）

本批坚持「先核实再修」，三路复核共推翻/校正了三条会误导下一批的旧口径：

1. **「`readBounded` 生产零调用」不成立**（§2.1）—— 它经 `ofString` 的 mapper 被 `rawPost` / `terminateSession` 调用。
2. **「`OAuthFlow` 每次新建 `HttpClient` 不 close」早已修** —— 现为 `HttpHolder` 共享实例；本批只修它两处响应体无上限。
3. **`WithRetry` 的 marker 短路只覆盖 `provider.stream()`** —— `shouldRetry` 的唯一生产调用点是 `AgentLoop:621`；MCP 传输层根本不走 `WithRetry`，故「响应体超限不重试」对 MCP 是防御性空转（不是缺陷，但不能写成「所有路径都遵守」）。

另把 §1.2 的「2701~2749ms」补注为**探针调小 idle 后的实测值**，生产默认是 120s / 600s，避免下批误读。

---

## 6. 明确没做 / 继续挂账（不假装收口）

| 项 | 为什么本批不动 |
|---|---|
| **§1.1 P0 Job Object 根治**（8.4） | 需扩权 `pom.xml` 的 `jna` scope、定 Job 句柄归属、拍板 90% vs 100% 捕获率（`OPEN-ITEMS §3.3`）。批次 3A 已实测机制有效但三样前置未齐，**单独立项**。 |
| **§1.2 P1 provider 相位 ESC 取消空窗** | B 路复核后建议**继续挂账**：`IdleGuard.wrap` 在 `http.send()` 之后，(a) 等响应头阶段物理上没有流可关；只扩展 IdleGuard 只能修 (b)(c)，正好是批次 3 明令禁止的「部分修复把已修假象钉死」。要全覆盖需重新实测 `sendAsync` 交接竞态 + 放开 `net/` 所有权。 |
| **§2.4 / §2.8 / §3.2 / §3.7** | 分别属「已声明取舍」「结构性重构」「需齐工拍板」「发布治理」，本批不动。 |
| **§2.16 `onToolsChanged` 回调异常穿透**（新登记） | C 路次要观察，窄修法已写进挂账（回调包 `try/catch(RuntimeException)` + 1 测试），本批未做，避免范围膨胀。 |
| **§3.1 ①③ 语义（截断提示 / 落盘给路径）** | 已定 ② 报错终止，其余留待后续。 |

---

## 7. 验证与自检 gate

| 项 | 结果 |
|---|---|
| 基线 | `mvn -B test` → **2593 全绿**，BUILD SUCCESS（与 `OPEN-ITEMS §0` 一致） |
| 全量验收 | `mvn -B clean test` → **Tests run: 2617, Failures: 0, Errors: 0, Skipped: 4** · BUILD SUCCESS · `jacoco:check` 通过 · Total time 03:20 |
| 增量核对 | `2617 = 2593 + 24`；24 = 7（BoundedReadsTest）+ 5（BoundedReadsDisciplineTest）+ 7（HttpTransportSseLineIterationTest）+ 1（AgentLoopTurnBoundaryCancelDisciplineTest）+ 2（HttpTransportTailFlushFullQueueTest）+ 2（McpClientDrainPushBudgetTest） |
| **自检 gate：既有测试不得删减** | `git status --short -- src/test/` **无任何 `M`**（既有测试文件 0 修改）；6 个测试文件全部是新增（`??`）→ **既有测试删除行 0** |
| 红线测试 | `TurnCancelTest` / `FullscreenLifecycleTest` / `AgentLoopToolPhaseCancelTest` / `AgentLoopTest` → 30 例全绿，一行未改 |
| 文档同步 | `OPEN-ITEMS.md`（§0 / §1.2 / §2.1 / §2.3 / §2.6 / §2.14~2.16 / §3.1 / §4 / §6）、`README.md` 三处状态行、`docs/srs.md` 状态行；表格列数机械校验 0 异常 |

### 交付物

- 生产：`net/BoundedReads.java`（新）、`net/BoundedBodyHandlers.java`、`mcp/HttpTransport.java`、`mcp/SseFrameParser.java`、`mcp/McpClient.java`、`mcp/OAuthFlow.java`、`llm/ModelDiscovery.java`、`llm/AnthropicProvider.java`、`llm/OpenAICompatProvider.java`、`loop/AgentLoop.java`、`tool/WebFetchTool.java`、`tool/WebSearchTool.java`、`cli/HeadlessHttpServer.java`
- 测试：6 个新类（24 例）
- 文档：本报告、`OPEN-ITEMS.md`、`README.md`、`docs/srs.md`

---

## 8. 下一批建议（按性价比）

1. **§2.16** 回调异常穿透：1 文件 + 1 测试，最低成本清掉一条 P3。
2. **§1.1 / §1.2 各自单独立项**：先把立项书写出来（前置条件、验收口径、测试纪律），别再塞进文档轮。`OPEN-ITEMS §1` 标题已写明。
3. **§3.2 代理语义**需要作者拍板；拍板前不要动 `ProxySettingsTest.unconfiguredSchemeFallsBackToDirect` 的断言前提。
4. 维护 `OPEN-ITEMS.md` 时**先改状态、再改 §0 数字**，第 5/6/7 批都在这一步失守过。
