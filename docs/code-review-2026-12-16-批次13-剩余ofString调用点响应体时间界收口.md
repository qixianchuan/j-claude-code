# 分期分批 Code Review · 第 13 批：剩余 `ofString` 调用点的响应体时间界收口（OPEN-ITEMS §2.22）

> 审查基线：`b6e3966`（0.7.0，测试 2649 例）→ 本轮后 **2654 例（2650 通过 / 4 跳过）**
> 范围：第 12 批报告「已知限制」留下的最后 4 处生产 `BoundedBodyHandlers.ofString()` 调用点
> （`ModelDiscovery` / `OAuthFlow`×2 / `HttpTransport.close()` 的 DELETE）—— 它们只有 4MiB
> 字节上限、**没有响应体时间界**（`HttpRequest.timeout()` 只保护到响应头）。
> 结论：新增 `BoundedBodyHandlers.sendAndRead`（`ofInputStream()` + `readStringWithIdleTimeout`）
> 统一「发送 + 有界读体」，三处 JSON 调用点接入；DELETE 改为 `ofInputStream()` 拿到响应头后立即关流；
> `BoundedReadsDisciplineTest` 新增零豁免规则禁止生产再用 `ofString`。补 5 例真实 `HttpServer` 回归
> （**先红后绿**：旧实现 6 失败 —— 4 个新用例 + 纪律新规则 + 扫描器自检）。
> 当前态以 [`OPEN-ITEMS.md`](OPEN-ITEMS.md) 为准。

---

## 0. 怎么发现的

第 8 批把 `ModelDiscovery` + `OAuthFlow`×2 三处裸 `ofString` 换装到 `BoundedBodyHandlers.ofString()`，
解决了「无上限入堆」；第 9 批把 `JCC_API_IDLE_TIMEOUT_MS` 的适用面扩到 MCP POST 响应体；
第 12 批把 provider 错误分支套上「空闲看门狗 + 取消轮询」并如实记下已知限制：
`ModelDiscovery` / `OAuthFlow` 响应体「有界但无空闲看门狗」。

按「同一族阻塞读还有哪里」逐点核对剩余 `http.send(..., ofString())` 生产调用点：

| 调用点 | 请求头超时 | 响应体读取 | 是否有时间界 |
|---|---|---|---|
| `ModelDiscovery.list`（`/v1/models`） | `timeout(8s)` | `http.send(req, BoundedBodyHandlers.ofString())` | ❌ 只封字节数 |
| `OAuthFlow.exchangeCode`（token） | `timeout(30s)` | 同上 ×2 | ❌ 只封字节数 |
| `OAuthFlow.refreshToken` | `timeout(30s)` | 同上 | ❌ 只封字节数 |
| `HttpTransport.close()` 的 DELETE | `timeout(10s)` | 同上（响应体被忽略） | ❌ 只封字节数 |

**缺陷形态**：对端发完响应头后停住不发完 body（网关半开连接 / 被拦截 / 异常代理最
常见形态之一）→ `HttpRequest.timeout()` 不再生效（第 7 批附录 B 发现 5），`ofString` 的
mapper 在 `readNBytes` 上无限阻塞：`/models` 卡住、OAuth 登录/刷新卡住、MCP `close()` 同步被吊住。

---

## 1. 改动（4 个生产文件 + 4 个测试文件）

| 文件 | 改动 | 说明 |
|---|---|---|
| `net/BoundedBodyHandlers.java` | 新增 `sendAndRead(HttpClient, HttpRequest, long idleMillis)`：`http.send(req, BodyHandlers.ofInputStream())` 拿响应头 + 在调用线程 `readStringWithIdleTimeout(response.body(), idleMillis)` 读体；返回新记录 `BoundedResponse(statusCode, headers, body)`。类注释 / `ofString()` Javadoc 同步改写（说明其生产零调用 + 无时间界） | `idleMillis <= 0` 与 `IdleGuard` 同口径（不做空闲检测，只留字节上限）；超限仍是 `ResponseBodyTooLargeException` |
| `llm/ModelDiscovery.java` | `http.send(ofString)` 改 `BoundedBodyHandlers.sendAndRead(..., bodyIdle)`；`bodyIdle = idle <= 0 ? 0 : min(全局 idle, TIMEOUT_SECONDS*1000)`；`catch IOException` 统一包成「模型列表拉取失败(网络/超时): …」（原只包 `ConnectException \| HttpTimeoutException`） | 默认 120s 全局 idle 时实际封顶 8s，与请求头超时同量级；`statusCode()/body()` 调用形态不变 |
| `mcp/OAuthFlow.java` | `exchangeCode` / `refreshToken` 两处改 `sendAndRead(..., bodyIdle)`；新增常量 `TOKEN_REQUEST_TIMEOUT_SECONDS = 30L` 同时供 `.timeout()` 与 `bodyIdle = idle <= 0 ? 0 : min(全局 idle, 30s)` 使用 | 非 200 / 缺 access_token / JSON 解析等错误语义与文案一字不变 |
| `mcp/HttpTransport.java` | `close()` 的 DELETE：`http.send(builder.build(), BodyHandlers.ofInputStream())` 放进 try-with-resources，拿到响应头后立即关流，**不再读取 body** | 响应体本就忽略；立即关流同时避免等待被卡住的 body。DELETE 失败仍由外层 `catch (Exception ignored)` 吞掉 |
| `net/BoundedReads.java` | 语义分层表更新：rawPost（`readStringWithIdleTimeout`）/ `ModelDiscovery`、`OAuthFlow`（`sendAndRead`）；`ofString` 标注为「保留出口（生产零调用）」 | 口径校准（第 9 批同款） |
| `net/Timeouts.java` · `cli/Cli.java` | `JCC_API_IDLE_TIMEOUT_MS` 适用面文案补「OAuth / 模型列表」（Javadoc + help 行） | 同一系统属性现在也管这两类响应体；不改环境变量键 / 默认值，`EnvVarDocDisciplineTest` / `HelpParityDisciplineTest` 不受影响 |
| `test/.../llm/ModelDiscoveryTest.java`（+1） | `stalledResponseBodyIsBoundedByIdleWatchdog`：本地 `HttpServer` 发完 200 响应头 + 半截 JSON 后停住；注入 `jcc.api.idle.timeout.ms=300`（`@ResourceLock(SYSTEM_PROPERTIES)`）；虚拟线程跑 `list()`，断言 3s 内返回且 `IOException` 含「空闲超时」 | 先红后绿锚点 |
| `test/.../mcp/OAuthIntegrationTest.java`（+2） | `exchangeCodeStalledResponseBody…` / `refreshTokenStalledResponseBody…`：同一 stalled token server + 300ms idle，断言 3s 内返回、`IOException` 含「空闲超时」 | 共用 `assertStalledBodyBoundedByIdleWatchdog` 辅助方法 |
| `test/.../mcp/HttpTransportCloseDeleteTest.java`（新，1 例） | 本地 `HttpServer` 先正常返回带 `Mcp-Session-Id` 的握手 JSON（进入 NEW 模式），DELETE 只发响应头 + 半截 body 后停住；虚拟线程跑 `transport.close()`，断言 DELETE 到达后 `close()` 3s 内返回 | 旧 `ofString` 形态 `close()` 会被挂住 |
| `test/.../net/BoundedReadsDisciplineTest.java`（+1 例，改 2 处） | 新增零豁免规则 `noProductionUseOfUntimedOfStringBodyHandler`：`src/main` 代码行不得出现 `BoundedBodyHandlers.ofString(`；`scannerActuallyFindsTheTargets` 自检目标改为 `BoundedBodyHandlers.sendAndRead(` / `readStringWithIdleTimeout(`（命中 ≥3）；原 `noUnboundedStringBodyHandlerInProduction` 提示语改为指向新出口 | 把「生产零调用 `ofString`」钉成机制 |

---

## 2. 先红后绿

把 3 个调用点源码（`ModelDiscovery.java` / `OAuthFlow.java` / `HttpTransport.java`）临时改回 HEAD（`b6e3966`）版本，跑
`ModelDiscoveryTest,OAuthIntegrationTest,HttpTransportCloseDeleteTest,BoundedReadsDisciplineTest`（`-Djacoco.skip=true`）：

- **旧实现：Tests run: 24, Failures: 6**
  - `ModelDiscoveryTest.stalledResponseBodyIsBoundedByIdleWatchdog`（3s 后仍在阻塞）
  - `OAuthIntegrationTest.exchangeCodeStalledResponseBodyIsBoundedByIdleWatchdog`
  - `OAuthIntegrationTest.refreshTokenStalledResponseBodyIsBoundedByIdleWatchdog`
  - `HttpTransportCloseDeleteTest.closeReturnsWithoutWaitingForStalledDeleteResponseBody`
  - `BoundedReadsDisciplineTest.noProductionUseOfUntimedOfStringBodyHandler`（列出旧 `ofString` 生产行）
  - `BoundedReadsDisciplineTest.scannerActuallyFindsTheTargets`（新自检目标仅命中 1 处 rawPost）
- **恢复本轮实现后：Tests run: 39, Failures: 0**（上述 4 类 24 例 + `BoundedBodyHandlersTest` 15 例）
- 注：恢复后需刷新被回退文件的 mtime（`Copy-Item` 保留旧 mtime 会导致 Maven 增量编译跳过重编，
  首次全量跑出现 4 个假红 —— 刷新时间戳重跑全量即绿，源码内容经 `git diff` 核对无异常）

---

## 3. 验证

| 项 | 结果 |
|---|---|
| 定向（5 类 39 例） | `ModelDiscoveryTest` 9 + `OAuthIntegrationTest` 8 + `HttpTransportCloseDeleteTest` 1 + `BoundedReadsDisciplineTest` 6 + `BoundedBodyHandlersTest` 15 —— 全绿 |
| 先红后绿 | 旧实现 24 例中 6 失败；恢复后 39/39 绿 |
| 全量 `mvn -B test`（PATH 含 git） | **Tests run: 2654, Failures: 0, Errors: 0, Skipped: 4** · BUILD SUCCESS · JaCoCo 门禁通过 |
| 既有测试删除 / 弱化 | 0 行删除（新增 1 个测试文件；纪律测试仅更新自检目标 + 新增规则） |
| 文档同步 | 本报告；`OPEN-ITEMS.md` 头部 + §0 + §2.22 + §4 + §6；`README.md`；`docs/srs.md`；`docs/工程记录-迭代过程.md`；`JCC_API_IDLE_TIMEOUT_MS` 适用面文案（README / README.en / USAGE / notes/41 / Timeouts / Cli help） |

---

## 4. 确认健康 / 不改

- 正常路径逐字不变：`ModelDiscoveryTest` 既有 8 例（OpenAI/Anthropic 列表、空列表、401/500、连接拒绝、URL 校验、`/v1` 不重复）、`OAuthIntegrationTest` 既有 6 例（token 交换、redirect_uri 透传、刷新、HTTP 400/500、Bearer）全绿；`BoundedBodyHandlersTest` 15 例（`ofString` 保留 API 语义）全绿
- `idle <= 0`（显式关闭看门狗）：`ModelDiscovery` / `OAuthFlow` 传 0 给 `readStringWithIdleTimeout`，保持旧口径「只封字节上限、不做空闲检测」
- `HttpTransport.close()` DELETE 仍由外层 `catch (Exception ignored)` 吞掉一切失败；`HttpRequest.timeout(10s)` 仍保护响应头阶段
- `BoundedBodyHandlers.ofString()` 仍为 public API（供测试/外部调用方），只是生产代码零调用并由纪律测试守住
- 未改 `HttpTransport` GET 下行流（有 IdleGuard、无取消轮询）与 WebFetch / WebSearch；OPEN-ITEMS §1.1 / §2.4 / §2.6 / §2.8 / §3 未动

---

## 5. 交付清单

- [x] `BoundedBodyHandlers.sendAndRead` + `BoundedResponse` 记录；`ModelDiscovery` / `OAuthFlow`×2 接入
- [x] `HttpTransport.close()` 的 DELETE 改为 `ofInputStream()` 拿到响应头后立即关流
- [x] `BoundedReadsDisciplineTest` 新增零豁免规则（禁止生产再用 `ofString`）+ 自检目标切换
- [x] 新增 / 扩充 5 例真实 `HttpServer` 回归（先红后绿：旧实现 6 失败）
- [x] 全量回归 2654 例（2650 通过 / 4 跳过），JaCoCo 门禁通过
- [x] `OPEN-ITEMS.md`（§0 基线 / 新增 §2.22 / §4 收口行 / §6 纪律测试 6 例）、`README.md`、`docs/srs.md`、`docs/工程记录-迭代过程.md`、环境变量适用面文案
- [x] 提交 + 推送（`git ls-remote origin refs/heads/master` 与本地 `rev-parse HEAD` 比对）

**遗留（如实记录）**：`HttpTransport` 的 GET 下行流仍是「有 `IdleGuard`、无 ESC 取消轮询」；
`ModelDiscovery` / `OAuthFlow` 的响应体空闲看门狗上限被自身请求头超时（8s / 30s）封顶，
不随 `JCC_API_IDLE_TIMEOUT_MS` 调大 —— 这与其「显式轻量操作、等待上限明显小于对话请求」的设计一致。
OPEN-ITEMS §3 待拍板项未动。