# 分期分批 Code Review · 第 12 批：provider 错误响应体读取的空闲 / 取消盲区（OPEN-ITEMS §2.21）

> 审查基线：`8826a03`（0.7.0，测试 2643 例）→ 本轮后 **2649 例（2645 通过 / 4 跳过）**
> 范围：第 11 批收口 provider 相位取消后，对相邻阻塞路径做扫尾复核时发现 —— 两个 provider 的
> `>=300` 错误响应体读取（`BoundedReads.readDiagnostic(..., 800, ...)`）是**裸读**，没有 IdleGuard / 取消轮询。
> 结论：错误分支套上「空闲看门狗 + 取消轮询」（与正常 SSE 路径同口径），补真实 `HttpServer` + 真实 `HttpClient` 的 6 例回归（**先红后绿**：旧实现 4 失败 / 2 对照通过）。
> 当前态以 [`OPEN-ITEMS.md`](OPEN-ITEMS.md) 为准。

---

## 0. 怎么发现的

第 11 批把正常 SSE 路径的 a/b/c 三窗口收口后，按「同一类阻塞读还有哪里」逐点核对两个 provider：

| 阻塞点 | 第 12 批前状态 | 是否有界 |
|---|---|---|
| 等响应头 | `CancellableHttp.sendAwaitingCancel`（第 11 批） | ✅ |
| SSE 首字节 / 帧间 `readLine()` | 取消感知 `IdleGuard`（第 11 批） | ✅ |
| **`>=300` 错误响应体 `readDiagnostic(errIn, 800)`** | `try (errIn = response.body()) { readDiagnostic(errIn, 800) }` —— **裸读** | ❌ |
| `EventStreamGuard` 失败路径（200 但非 SSE） | 直接关流、不读 body | ✅ |
| `HttpTransport` / WebFetch / WebSearch 响应体 | 已有各自空闲看门狗/空闲超时 | 不在本批范围 |

**缺陷形态**：网关/代理返回 429/500/502 响应头后卡住不发完 body（或只发半截 JSON 就挂起）——
这是「网关过载 / 被拦截」最常见的半开连接形态。`HttpRequest.timeout()` 在收到响应头后不再保护
body 阶段（第 7 批附录 B 发现 5 已写明），`readNBytes(800)` 于是一直等；错误分支不在 IdleGuard
覆盖内，也没有取消检查 → 修复前 `provider.stream()` 无限阻塞，按 ESC 也无效。

---

## 1. 改动（2 个生产文件 + 1 个测试文件）

| 文件 | 改动 | 说明 |
|---|---|---|
| `llm/AnthropicProvider.java` | `>=300` 分支：`BoundedReads.readDiagnostic(response.body(), 800, UTF_8)` 改为先 `IdleGuard.wrap(response.body(), errIdle, cancelCheck)` 再 `readDiagnostic`；try-with-resources 仍关 `guardedErr`；读完后 `wasCancelledClosed` → `CancellationException("用户取消了本轮")`，`wasIdleClosed` → `errorBody = "(读取错误响应体超时:超过 N ms 未收到新数据)"` | 仍抛 `HttpStatusException(status, headers, body)` —— `WithRetry` 按状态码的重试判定不变；`errIdle = Timeouts.idleMillis()` |
| `llm/OpenAICompatProvider.java` | 同上（对称修改） | 同上 |
| `llm/ProviderErrorBodyGuardTest.java`（新，6 例） | 真实 `HttpServer` + 真实 `HttpClient`；两个 provider × 三组：**取消唤醒** / **空闲超时有界返回** / **完整错误体对照** | 取消断言 3s 内返回且 `elapsed<2.5s`、`CancellationException`、`isInterrupted()==false`；空闲超时断言 `HttpStatusException(500)` 且 body 含「读取错误响应体超时」；对照断言完整 500 body 原样带进异常 |

---

## 2. 先红后绿

把两个 provider 的 `>=300` 分支临时改回旧实现（裸读 `response.body()`、无取消/空闲判定）：

- `ProviderErrorBodyGuardTest`：**Tests run: 6, Failures: 4** —— 恰好「取消 ×2 + 空闲超时 ×2」红，
  「完整错误体」对照 ×2 保持绿（证明旧实现的正常错误路径本来没问题，红只来自两个盲区）
- 恢复本轮实现后：**Tests run: 6, Failures: 0**（time ≈1.1~2.1s）

---

## 3. 验证

| 项 | 结果 |
|---|---|
| 定向（5 类 28 例） | `ProviderErrorBodyGuardTest` 6 + `AnthropicProviderTest` 10 + `OpenAICompatProviderTest` 3 + `ProviderCancelWindowTest` 6 + `HttpStatusExceptionRetryIntegrationTest` 3 —— 全绿 |
| 先红后绿 | 旧实现 6 例中 4 失败；恢复后 6/6 绿 |
| 全量 `mvn -B test`（PATH 含 git） | **Tests run: 2649, Failures: 0, Errors: 0, Skipped: 4** · BUILD SUCCESS · JaCoCo 门禁通过 |
| 既有测试删除 | 0 行删除（新增 1 个测试文件） |
| 文档同步 | 本报告；`OPEN-ITEMS.md` 头部 + §0 + §2.21 + §4；`README.md`；`docs/srs.md`；`docs/工程记录-迭代过程.md` |

---

## 4. 确认健康 / 不改

- 完整的错误响应体仍逐字读出并进入 `HttpStatusException.body()` → `WithRetry.shouldRetry` 的状态码 / `Retry-After` 判定不受影响（`HttpStatusExceptionRetryIntegrationTest` 3 例绿）
- `idle<=0`（用户显式关闭空闲超时）时取消轮询仍生效（第 11 批 `IdleGuard` 三参语义）；错误体读取继承同一口径
- 未改 `EventStreamGuard` 失败路径；未改 `HttpTransport` / WebFetch / WebSearch
- OPEN-ITEMS §1.1 / §2.4 / §2.6 / §2.8 / §3 未动

---

## 5. 交付清单

- [x] 两个 provider 的 `>=300` 错误响应体读取套上「空闲看门狗 + 取消轮询」，保留 `HttpStatusException` 状态码语义
- [x] `ProviderErrorBodyGuardTest` 6 例（取消 / 空闲超时 / 完整错误体对照，先红后绿）
- [x] 全量回归 2649 例（2645 通过 / 4 跳过），JaCoCo 门禁通过
- [x] `OPEN-ITEMS.md`（§0 基线 / 新增 §2.21 / §4 收口行）、`README.md`、`docs/srs.md`、`docs/工程记录-迭代过程.md`
- [x] 提交 + 推送（`git ls-remote origin refs/heads/master` 与本地 `rev-parse HEAD` 比对）

**已知限制**：`HttpTransport` 的 GET 下行流与 `ModelDiscovery` / `OAuthFlow` 的响应体读取不在本批范围
（前者有 IdleGuard 无取消轮询、后者有界但无空闲看门狗）；它们不属于 provider 回合，未纳入本次「provider 错误响应体」收口。