# 分期分批 Code Review · 第 11 批：§1.2 provider 相位 ESC 取消盲区（a/b/c 三窗口收口）

> 审查基线：`6d764a8`（0.7.0，测试 2634 例）→ 本轮后 **2643 例（2639 通过 / 4 跳过）**
> 范围：OPEN-ITEMS §1.2（原 P3）——「等响应头 / 首字节未到 / 帧间空隙」三个阻塞窗口里 ESC 无效
> 结论：按第 3 批留下的线索把三窗口**一次收齐** —— `sendAsync` 轮询取消（窗口 a）+ 取消感知 `IdleGuard` 从外部关流（窗口 b/c）；保持「取消不依赖中断标志」红线；补真实 `HttpServer` + 真实 `HttpClient` 的两 provider × 三窗口 6 例回归（先红后绿）+ `IdleGuard` 直测 3 例。
> 当前态以 [`OPEN-ITEMS.md`](OPEN-ITEMS.md) 为准。

---

## 0. 为什么是这一批

第 9/10 批之后，OPEN-ITEMS 里不需要拍板、可直接推进的技术项只剩 §1.2（§1.1 / §2.4 / §2.6 / §2.8 / §3 均需拍板或属结构性重构）。

§1.2 之前挂账的原因（第 3 批实测，保留在 OPEN-ITEMS）：

- `sendAsync` + `cf.cancel(true)` 的 CompletableFuture 在**响应头到达即 complete**，而真实 SSE 一定先发响应头再逐帧写 → 只修 (a) 等响应头，修不了 (b) 首字节未到 / (c) 帧间空隙；
- `interrupt` provider 相位：实测直接回归 R548（`ClosedByInterruptException`），且 `InterruptedException` 在 `AgentLoop` 里无人接；
- 全面响应式消费：改动面远超约束，还会打破 `same-thread=true` 假设；
- **有效线索**：批次 3B E6「从外部 `close(response.body())`」307ms、中断标志干净 —— 正是 `IdleGuard` 的现成机制。

本批把两套机制**组合**：窗口 (a) 归 `sendAsync` + 取消轮询（①）；窗口 (b)(c) 归 `IdleGuard` 取消感知变体（②）。单做任何一半都是第 3 批明令禁止的「部分修复」，本批两半同批落地。

---

## 1. 改动

| 文件 | 改动 | 说明 |
|---|---|---|
| `net/CancellableHttp.java`（新） | `sendAwaitingCancel(http, request, cancelled)`：`sendAsync(..., BodyHandlers.ofInputStream())` + 每 50ms `future.get(50ms)` 轮询取消；`cancelled` 为真 → `future.cancel(true)` + 抛 `CancellationException("用户取消了本轮")`；中断时 `cancel(true)` 并恢复中断位；`ExecutionException` 解包（IOException / RuntimeException / Error 原样，其余包 IOException）；取消或中断输掉竞态时 `whenComplete` 关掉稍后到达的响应体 | **只负责窗口 (a) 等响应头**。不调用任何 `Thread.interrupt()` |
| `net/IdleGuard.java` | 新增三参 `wrap(in, idleMillis, BooleanSupplier cancelCheck)` 与 `wasCancelledClosed(in)`；`Guarded` 增 `volatile boolean cancelledClosed`；看门狗在 `cancelCheck != null` 时按 `CANCEL_POLL_MS=100ms` 步长轮询取消（命中 → `markCancelledClosed()+close()`）与空闲超时；两参 `wrap(in, idle)` 委托为 `cancelCheck=null`（步长仍 `min(1s, limit)`，逐字同旧语义）；`idle<=0` 且 `cancelCheck!=null` 仍起看门狗（只轮询取消，不判空闲） | **只负责窗口 (b)(c)**：从外部关流唤醒阻塞的 `readLine()`；空闲超时语义/节拍不变 |
| `llm/AnthropicProvider.java` | `http.send(...)` → `CancellableHttp.sendAwaitingCancel(http, httpRequest, cancelCheck)`；`IdleGuard.wrap(body, idle)` → 三参带 `cancelCheck`；`catch (IOException)` 里先判 `wasCancelledClosed(in)` → 抛 `CancellationException("用户取消了本轮")`，再判 `wasIdleClosed` | `cancelCheck = () -> listener != null && listener.isCancelled()`（与既有协作式取消同一口径） |
| `llm/OpenAICompatProvider.java` | 同上（对称修改） | 同上 |
| `llm/ProviderCancelWindowTest.java`（新，6 例） | 真实 `HttpServer` + 真实 `HttpClient`；两个 provider × 三窗口 `HEADER_WAIT` / `ZERO_FRAME` / `INTER_FRAME_GAP`；虚拟线程跑完整 `stream()`，取消后断言 3s 内返回且 `elapsed < 2.5s`、异常是 `CancellationException`、线程 `isInterrupted()==false`；帧间空隙用例断言已产出文本「前半段」已交给 listener | 满足第 3 批测试纪律：不用「立即 `isCancelled()` 的假 provider」；零帧/帧间两类真实用例齐全 |
| `net/IdleGuardTest.java`（+3 例） | `cancelCheckClosesStuckStreamAndMarksCancelled` / `cancelCheckWorksEvenWhenIdleTimeoutDisabled` / `idleTimeoutStillFiresWhenCancelWatchEnabledButNotCancelled` | 取消关流与空闲超时互不误记；`idle<=0` 只关空闲超时、不关取消 |

---

## 2. 先红后绿

把两个 provider 的调用临时改回旧实现（`http.send(httpRequest, BodyHandlers.ofInputStream())` + 两参 `IdleGuard.wrap(body, idle)`）后：

- `ProviderCancelWindowTest`：**Tests run: 6, Failures: 6**（Anthropic × 三窗口 + OpenAI × 三窗口全红，失败信息均为 `xxx 窗口：置取消后 3s 内必须返回（旧实现会盲等到响应头/idle 超时）`）
- 恢复本轮实现后：**Tests run: 6, Failures: 0**（耗时 ≈1.1~1.8s，单次取消延迟亚秒级）；`IdleGuardTest` 7/7 绿

---

## 3. 测试纪律对照（第 3 批 §2 定的四条）

| 纪律 | 本批落法 |
|---|---|
| 真实 `HttpServer` + 真实 `HttpClient` | `ProviderCancelWindowTest` 全用本地 `HttpServer` + 真实 `HttpClient`，两个 provider 均实跑 |
| 不用「立即 `isCancelled()` 的假 provider」 | 用虚拟线程跑完整 `provider.stream()`，取消由 `AtomicBoolean` 在阻塞建立后置位 |
| 补 (b)(c) 两类真实零帧/帧间用例 | (b)=`ZERO_FRAME`（只发响应头）、(c)=`INTER_FRAME_GAP`（先发一段文本增量再停住） |
| 取消不依赖中断标志 | 断言 worker 线程 `isInterrupted()==false`；实现中无 `Thread.interrupt()` 调用；原有的逐帧 `listener.isCancelled()` 快路径保留 |

---

## 4. 验证

| 项 | 结果 |
|---|---|
| 定向（8 类 55 例） | `ProviderCancelWindowTest` 6 + `IdleGuardTest` 7 + 既有 Provider 回归 42 —— 全绿 |
| 先红后绿 | 旧实现下 `ProviderCancelWindowTest` 6/6 红；恢复后 6/6 绿 |
| 全量 `mvn -B test`（PATH 含 git） | **Tests run: 2643, Failures: 0, Errors: 0, Skipped: 4** · BUILD SUCCESS · JaCoCo 门禁通过 |
| 既有测试删除 | 0 行删除（`IdleGuardTest` 纯新增 3 方法；另新增 1 个测试文件） |
| 文档同步 | 本报告；`OPEN-ITEMS.md` 头部 + §0 + §1 + §1.2 + §4；`README.md`；`docs/srs.md`；`docs/工程记录-迭代过程.md` |

---

## 5. 确认健康 / 不改（如实登记）

- `AutoCompactor` 直接调 `provider.stream(...)` 传的是仅带 `onTextDelta` 的 lambda，默认 `isCancelled()==false` → `cancelCheck` 恒 false：等响应头走 `sendAsync` 但无取消命中，超时/响应语义与旧实现一致；AgentLoop 压缩返回后重检 `cancelRequested` 的既有收口语义不变
- `HttpTransport` / `WebFetchTool` / `WebSearchTool` / `BoundedBodyHandlers` 的 `IdleGuard.wrap` 两参调用全部未动（步长、判定同旧）
- `>=300` 读诊断体、`EventStreamGuard` 校验分支未动
- OPEN-ITEMS §1.1 / §2.4 / §2.6 / §2.8 / §3 未动

---

## 6. 交付清单

- [x] `net/CancellableHttp`（窗口 a）+ `IdleGuard` 取消感知变体（窗口 b/c），两半同批
- [x] 两个 provider 接入；`wasCancelledClosed` → `CancellationException` 翻译（部分输出由 AgentLoop 既有 `finishCancelledTurn` 保留）
- [x] `ProviderCancelWindowTest` 6 例（先红后绿）+ `IdleGuardTest` 3 例
- [x] 全量回归 2643 例（2639 通过 / 4 跳过），JaCoCo 门禁通过
- [x] `OPEN-ITEMS.md`（§0 基线 / §1 定级表 / §1.2 标已修并留历史 / §4 收口行）、`README.md`、`docs/srs.md`、`docs/工程记录-迭代过程.md`
- [x] 提交 + 推送（`git ls-remote origin refs/heads/master` 与本地 `rev-parse HEAD` 比对）

**已知限制**：取消感知看门狗只覆盖 provider 的 SSE 响应体读取三窗口；auto-compaction 的摘要请求期间按 ESC 仍是「置标记、压缩返回后收口」（既有口径，见 `AgentLoop` 压缩后重检）；`CancellableHttp` 的「取消输掉竞态 → 迟到响应体关闭」路径无独立单测（竞态窗口无法稳定构造，靠 `whenComplete` 防御）。