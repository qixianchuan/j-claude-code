# 分期分批 Code Review · 第 9 批：2026-11-27 收尾提交复核与口径校准

> 审查基线：`aac983f`（0.7.0，测试 2624 例）→ 本轮后 **2632 例（2628 通过 / 4 跳过）**
> 范围：`80008f0..aac983f` 的生产改动 + 其后的注释/文档口径 + 迟到测试缺口
> 结论：**`aac983f` 的 4 处生产改动未发现逻辑回归**；修复 **4 组注释/文档漂移**；补齐 **8 个测试**（其中 1 个先红后绿）。
> 当前态以 [`OPEN-ITEMS.md`](OPEN-ITEMS.md) 为准；本文的「基线 / 未修」均为本轮当时快照。

---

## 0. 是否需要再开一批：需要，但只开聚焦的「第 9 批」

判断依据：

1. **第 1~8 批 + 专家复核的覆盖面仍然有效**：那套四面复审针对 R541~R548 收官时的代码；其后 `master` 只新增了 **1 个生产提交** `aac983f`（2026-11-27，4 个生产文件 + 2 个测试文件 + 文档）。没有理由重开全仓四面复审。
2. **但 `aac983f` 只经过轻量「分批回查」**（工程记录「2026-11-27 分批回查」A/B/C 三行），没有对抗式复核，也没检查它自己制造的注释/文档漂移。它把 `HttpTransport.rawPost` 从「`http.send(..., ofString())` 一步到位」换成「`ofInputStream()` 先拿响应头 + `readStringWithIdleTimeout` 在调用线程读流」，而 `BoundedBodyHandlers` / `BoundedReads` 的类注释仍停在旧实现上。
3. **两处「2026-11-27 已修」没有配回归用例**：§2.20 的缺主机名同源判断；`readStringWithIdleTimeout` 新出口没有直接单测；`ProcessTree` 全仓没有用例直接调它的两个公共重载。项目纪律是「每个修复都要配一个能复现该缺陷的测试」「注释必须与实现一致」—— 这两条正是本批的着力点。

所以：**不重开四面复审，按 A（逻辑复核）/ B（口径校准）/ C（测试补强 + 全量回归）三路收口**。

| 路 | 范围 | 结论 |
|---|---|---|
| A | `aac983f` 4 处生产改动逻辑复核 | 无逻辑回归；2 处测试缺口、1 处「零直测」记录在案 |
| B | 注释 / 文档口径 | 4 组漂移，已修 |
| C | 测试补强 + 全量回归 | 新增 8 例（1 例先红后绿）；全量 2632 例绿、JaCoCo 门禁通过 |

---

## 1. A 路：`aac983f` 逐项复核

| # | 改动 | 复核结论（证据） |
|---|---|---|
| A1 | `BoundedBodyHandlers.readStringWithIdleTimeout` + `HttpTransport.rawPost` 改 `ofInputStream()` | **正确**。① 流关闭：`readBounded` 的 `try (in)` 覆盖正常读完 / 超限 / 空闲超时 / 读取失败四条出口，`Guarded.close()` 会连带关底层流并让看门狗退出；② 超限语义：`failure.getCause()` 就是 `ResponseBodyTooLargeException`（`extends IOException`），直接被上层看到，`WithRetry.shouldRetry` 的 `instanceof` 标记判定继续命中；③ `idleMillis <= 0` 时 `IdleGuard.wrap` 原样返回，不做空闲检测、只保留字节上限；④ 空闲超时被翻译成带毫秒数的明确消息（既有 `HttpTransportBoundedResponseTest.postReportsResponseBodyIdleTimeout`） |
| A2 | `ProcessTree.taskkill` 返回 `boolean` + JVM 回退 | **正确**。仅 `waitFor(5s) && exitValue() == 0` 视为成功；超时、`InterruptedException`（已恢复中断位）、`IOException/SecurityException` 一律 `false` 走回退；`finally` 对仍存活的辅助 `taskkill` 进程 `destroyForcibly`，避免超时/中断时残留挂起进程。两个重载在 Windows 上的成功路径与「目标已退出」容忍已由新增 `ProcessTreeTest` 直测 |
| A3 | `HttpTransport.sameOrigin` 要求两侧 `getHost()` 非空 | **正确**。旧口径 `eqIgnoreCase(a.getHost(), b.getHost())` 在两侧都是 `null` 时为真；`https:///sse` + `https:///messages` 这类合法层级 URI 会被误判成「同源」，加固后拒绝。新增 `LegacyEndpointOriginTest.missingHostnameOnBothSidesIsRejected` 钉住（先红后绿，见 §3） |
| A4 | `McpClient.drainPush` 隔离 `onToolsChanged` 的 `RuntimeException` | **正确**。只隔离观察者回调的运行时异常；`refreshTools()` 的 `IOException` 仍走原 `catch (IOException refreshFailed)` 分支（保留旧清单 + `recordError`）；清单替换发生在回调之前，回调失败后新清单仍生效（`McpDynamicToolsTest.notificationCallbackFailureDoesNotInterruptToolCall`） |

### 1.1 复核中发现的测试缺口（本轮已补 / 已记录）

- **A3（OPEN-ITEMS §2.20）原本没有用例**：既有 `LegacyEndpointOriginTest` 只覆盖相对路径 / 绝对同源 / 异源 / 降级 / 异端口 / 非 http 六类，缺主机名这一条没有任何锚点 → 本轮补 1 例（§3）。
- **A2（OPEN-ITEMS §2.19）的回退分支没有决定论单测**：同用户活子进程的 `taskkill` 总是成功，「`taskkill` 返回非 0 → 走 JVM 回退」不引入注入接缝就造不出确定性的失败条件。本轮只直测了两个公共入口的成功路径与已退出容忍，**回退分支的验证仍是代码审查级**，如实记录、不冒充回归锚点。
- **`ProcessTree` 全仓零直测**：此前只有 `BashProcessTreeTest` 经 `BashTool` 间接触及 `taskkill` → 本轮新增 `ProcessTreeTest`（3 例）。
- **`readStringWithIdleTimeout` 没有直接单测**：此前只有经 `HttpTransport` 的集成用例 → 本轮补 4 例（正常读完关流 / `idle<=0` 关闭看门狗 / 超限保留标记 / 空闲超时文案）。

---

## 2. B 路：注释 / 文档口径漂移（已修）

| # | 位置 | 旧口径（失真） | 校准后 |
|---|---|---|---|
| B1 | `net/BoundedBodyHandlers` 类注释、`ofString()` Javadoc、`readStringWithIdleTimeout` Javadoc | 仍写「`rawPost` 只需替换 BodyHandler 实参，三个契约签名与逻辑完全不动」「`ofString()` 是给 `rawPost` 用的默认出口」；新方法只有一行注释，缺 `@param/@return/@throws`（开发指南 §4.1 要求 public 方法齐备） | 区分两个出口：`ofString()` 服务其余 `http.send` 调用点（ModelDiscovery / OAuthFlow / `HttpTransport.close()` 的 DELETE）；`rawPost` 自 2026-11-27 起走 `readStringWithIdleTimeout`，入参改为私有记录 `PostResponse`。新方法补全 Javadoc：流由方法负责关闭、`idleMillis<=0` 语义、超限/超时异常类型 |
| B2 | `net/BoundedReads` 类注释语义分层表 | `HttpTransport.rawPost / terminateSession → BoundedBodyHandlers.ofString` | 拆开写：`rawPost`（`readStringWithIdleTimeout`）/ `terminateSession` 等 `http.send` 调用点（`ofString`）→ 都委托 `readAtMost` |
| B3 | `JCC_API_IDLE_TIMEOUT_MS` 说明（`net/Timeouts` 类注释、`README.md`、`README.en.md`、`USAGE.md`、`docs/notes/41-env清单.md`、`Cli.help`） | 只写「SSE 流内最长无数据时间」；实际上 `rawPost` 的响应体读取也读 `Timeouts.idleMillis()` | 统一改为「SSE / 网页抓取 / MCP HTTP POST 响应体最长无数据时间（0=关闭看门狗）」（英文版同步） |
| B4 | `HttpTransport.rawPost` Javadoc | `@return 服务端响应(字符串体)`，`@throws` 只写网络错误/中断 | `@return` 改为状态码、响应头与有界读取后的响应体文本；`@throws` 补「响应体超限或空闲超时」 |

> 未动：`docs/notes/41-env清单.md` 的「源码位置」列是历史行号，不属于本轮校准范围。

---

## 3. C 路：新增测试（8 例）

| 测试类 | 新增用例 | 钉住的性质 |
|---|---|---|
| `net.BoundedBodyHandlersTest`（+4） | `idleGuardedReadReturnsBodyAndClosesUnderlyingStream` | 正常响应逐字返回 + 底层流被关闭 |
| | `idleGuardedReadWithNonPositiveIdleDisablesWatchdog` | `idle<=0` 与 `IdleGuard` 同口径：不做空闲检测，读取结果与关流责任不变 |
| | `idleGuardedReadKeepsTypedMarkerWhenBodyTooLarge` | 超限异常「本身」是 `ResponseBodyTooLargeException`，不会被空闲超时分支吞成普通 `IOException`；提前退出也关流 |
| | `idleGuardedReadTurnsIdleCloseIntoReadableTimeout` | 阻塞流被看门狗关流后，异常消息含「响应体空闲超时」与毫秒数 |
| `mcp.LegacyEndpointOriginTest`（+1） | `missingHostnameOnBothSidesIsRejected` | 两侧 `getHost()==null` 不得判同源（§2.20 回归锚点） |
| `ProcessTreeTest`（新文件，+3） | `killTreeProcessTerminatesLiveChild` / `killTreeByPidTerminatesLiveProcess` / `killTreeToleratesProcessThatAlreadyExited` | 两个公共入口能终止存活子进程；目标已退出时不抛异常 |

**先红后绿证据（A3）**：把 `sameOrigin` 临时改回旧口径（`eqIgnoreCase(a.getHost(), b.getHost())`）后
`LegacyEndpointOriginTest` 实测 `Tests run: 7, Failures: 1`（新用例失败）；恢复加固实现后 7/7 绿。

---

## 4. 确认健康 / 不改（如实登记，不编造缺陷）

| 项 | 结论 |
|---|---|
| 编译告警 | 全量编译通过；fresh worktree 预推送门禁日志里的 9 条 javac 告警（try-with-resources 资源未托管 3：`AnthropicProvider` / `OpenAICompatProvider` / `SessionTest` 各 1；已过时 API 2：`OAuthIntegrationTest`；测试内 `HttpClient` 未关闭 4：`HttpTransportIntegrationTest`）全部位于**本轮未改动**的既有文件；本轮改动与新增的文件 **0 新增告警** |
| `BoundedBodyHandlers.ofString()` | 仍被 ModelDiscovery、OAuthFlow×2、`HttpTransport.close()` 的 DELETE 使用；`BoundedReadsDisciplineTest` 5 例绿，未触发「第二份实现」 |
| `WithRetry` 超限短路 | `ResponseBodyTooLargeException` 被直接抛出（不套 `HttpClient` 解包层），`instanceof` 判定仍命中；`WithRetryTest` 绿 |
| 跳过用例数 | 全量 4 个跳过 = 平台条件（2 例 `@DisabledOnOs(WINDOWS)` + 大小写敏感文件系统 1 例 + 符号链接权限 1 例）。本机首次跑出 5 个跳过是环境差：PATH 无 git 时 `CliGitContextTest` 按设计 `assumeTrue` 跳过；把 git 加入 PATH 后 2/2 通过、回到 4 个跳过 |
| OPEN-ITEMS 其余开放项 | §1.1（8.4 Windows 孤儿进程，P2）、§1.2（provider 相位取消盲区，P3）、§2.4 / 2.6 / 2.8 与 §3 待拍板项 **本轮未动**，状态以 `OPEN-ITEMS.md` 为准 |

---

## 5. 验证

| 项 | 结果 |
|---|---|
| 定向（3 个测试类） | `LegacyEndpointOriginTest` 7、`BoundedBodyHandlersTest` 15、`ProcessTreeTest` 3 —— 全绿 |
| 先红后绿 | 旧口径下 `LegacyEndpointOriginTest` 7 例中 1 失败；恢复后 7/7 绿 |
| 全量 `mvn -B test`（PATH 含 git） | **Tests run: 2632, Failures: 0, Errors: 0, Skipped: 4** · BUILD SUCCESS · JaCoCo 门禁通过 |
| 既有测试删除 | 0 行删除（2 个既有测试文件为纯新增方法，另新增 1 个测试文件） |
| 文档同步 | README / README.en / USAGE / SRS 状态行 / OPEN-ITEMS / 工程记录 / notes/41 / 批次 9 报告（本文件） |

---

## 6. 交付清单

- [x] A 路：`aac983f` 4 处生产改动逐项复核（无逻辑回归）
- [x] B 路：4 组注释/文档口径漂移修复（BoundedBodyHandlers / BoundedReads / `JCC_API_IDLE_TIMEOUT_MS` 适用面 / `rawPost` Javadoc）
- [x] C 路：新增 8 个测试（+1 先红后绿锚点）；`ProcessTreeTest` 新文件
- [x] 全量回归：2632 例（2628 通过 / 4 跳过），JaCoCo 门禁通过
- [x] `OPEN-ITEMS.md`（校准头部 + §0 基线 + §2.19/§2.20 证据列 + §4 收口行）
- [x] `README.md` / `docs/srs.md` / `docs/工程记录-迭代过程.md` 状态行与导航同步
- [x] 提交 + 推送（`git ls-remote origin refs/heads/master` 与本地 `rev-parse HEAD` 比对）

**已知限制（不假装收口）**：§2.19 的 `taskkill` 失败回退分支仍无决定论单测（需注入接缝才能构造活进程失败条件）；OPEN-ITEMS 的 P2/P3 开放项与待拍板决策本批未动。