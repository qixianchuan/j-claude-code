# 分期分批 Code Review · 第 7 批：交接复核（主审独立核实）

> 日期：2026-11-15
> 起点 HEAD `6c8d821`（第 6 批）· 工作区含**批次 7 在途改动**（10 个未提交文件）
> 本轮性质：**只读复核**。在途改动是别人正在做的工作，**未修改、未 revert、未提交任何代码文件**。
> 基线：`JAVA_HOME=D:/software/jdk-21.0.2 /c/tools/apache-maven-3.9.9/bin/mvn -B test` → **2587 全绿**

---

## 0. 为什么本批改成「只读交接复核」

原计划第 3 批 = 协议数据面 + 两条 P0/P1 根治。拉取后发现：

- **批次 3~6 已由别人做完**：`9c2be44`（3 协议数据面与根治可行性）、`4520a90`（4 文档口径与决策收口）、
  `f0f6aa9`（5 挂账清零与纪律固化）、`6c8d821`（6 Hooks 外层注入专项）。
- **`docs/OPEN-ITEMS.md` 已建立**为单一挂账来源 —— 这正是批次 1 报告 §6.3 提的建议，已被采纳，
  且明写「报告正文的未修/待定是当时快照，一律不作当前态使用」。
- **工作区有 10 个在途改动**（新增 `net/BoundedBodyHandlers.java` / `ResponseBodyTooLargeException.java`
  + 5 个生产文件 M + 3 个新测试类），做的正是 `OPEN-ITEMS` §2.1（rawPost 限流）与 §2.13（Hooks 会话级收敛）。

结论：本轮不该再开新战场，也不该碰在途代码。改为**验证在途工作健康度 + 核对权威清单当前态 + 找文档漂移**。

---

## 1. 基线验证（在途改动健康）

| 检查 | 结果 |
|---|---|
| 全量 `mvn -B test` | **Tests run: 2587, Failures: 0, Errors: 0, Skipped: 4** · BUILD SUCCESS |
| 与已提交 HEAD（第 6 批 2570）的差 | **+17**，恰等于 3 个新测试类的用例数 |
| 3 个新测试类独立定向跑 | 17/17 全绿（`BoundedBodyHandlersTest` 9 · `HttpTransportBoundedResponseTest` 3 · `SessionHooksShareTest` 5） |
| 新测试断言密度 | 9/3/5 个 `@Test`，共 **60 个断言**；覆盖超限边界、精确上限、UTF-8、系统属性接缝、非法值、JSON/SSE 字节完整、`/model` 切换、实例级幂等、并发共享 |

未见「零命中式假绿」。

---

## 2. 权威清单（`OPEN-ITEMS.md`）当前态核对

| 项 | 清单声称 | 代码实测 | 判定 |
|---|---|---|---|
| §1.1 **P0** 8.4 根治（Job Object） | 未修，三项前置未齐 | 全仓 grep `JobObject`/`TerminateJob`/`AssignProcessToJob`/`CREATE_SUSPENDED` → **无** | ✅ 清单准确，确实未实施 |
| §1.2 **P1** provider 相位 ESC 取消盲区 | 未修，三方案全挂账 | grep `sendAsync`/`CompletableFuture`/`closeResponseBody` in `llm/`+`net/` → **无** | ✅ 清单准确 |
| §4 已收口 / §5 确认健康 | 明确「别再重复查」 | 与批次 1~2 报告结论一致 | ✅ 本批未重复查 |

> 两条根治专项仍是**最难且最有价值**的欠账，但 `OPEN-ITEMS` 已把「为什么不做」（前置条件、方案实测结论、
> 测试纪律）写得比任何一份报告正文都清楚。**后续批次应直接读 §1 立项，不要再重复做可行性验证。**

---

## 3. 主审独立发现：文档口径漂移

> 本节是**主审自己**在交接复核阶段发现的缺陷。两路深度复核另在在途代码里发现
> **2 个真缺陷**（附录 A 的 `WARNED_MATCHERS` 竞态、附录 B 的 `Long.MAX_VALUE` 溢出），
> 合计本批共 3 个待修项，见附录 A.4 / B.4 的合并 Top 5。

### 3.1 三处状态行与实测不符

| 位置 | 自称 | 实测 |
|---|---|---|
| `README.md:10` / `:141` / `:344` | `2560 个测试(2556 通过 / 4 跳过)` | **2587**（工作区）/ 2570（已提交 HEAD） |
| `docs/srs.md:6` | `2560 测试全绿(4 skipped)` | 同上 |
| `docs/OPEN-ITEMS.md:16`（§0 基线） | **`2560 全绿（2556 通过 / 4 skipped）`** | 同上 |

`OPEN-ITEMS.md` 头部写「**同步于第 6 批（2026-11-15 校准）**」，但 §0 基线数字仍是**第 4 批**的 2560 —— 头部与正文自相矛盾，而它自称「唯一权威口径」。

### 3.2 失守点定位

| 提交 | 动了哪些状态行文档 | 漏了什么 |
|---|---|---|
| `4520a90`（第 4 批） | README + SRS + OPEN-ITEMS + 工程记录 | — 建立了三处同步与单一挂账来源 |
| `f0f6aa9`（第 5 批，2568） | README + OPEN-ITEMS | **没同步 SRS**；且两处都没把测试数从 2560 改到 2568 |
| `6c8d821`（第 6 批，2570） | 只改 OPEN-ITEMS 8 行（挂账状态） | **没校准 §0 基线**；README/SRS 未动 |

即：批次 4 建立的「三处状态行同步」纪律，在批次 5 就断了一次，批次 6 未补。
**建议**：在途批次 7 提交时一并校准（README 3 处 + SRS 1 处 + OPEN-ITEMS §0），
并在 `OPEN-ITEMS` 的维护纪律里加一条「**校准头部时须同步核对 §0 数字**」。

> 本轮**不代改**：状态行是「批次提交时同步」的产物，在途工作尚未提交，第三方此刻改动会与作者提交冲突。

---

## 4. 交叉验证：在途改动的两个易漏点

**① 超限异常会不会被误判为可重试网络错误**（最容易漏的隐蔽回归）

`ResponseBodyTooLargeException extends IOException`，若消息恰含重试关键词，`WithRetry.shouldRetry` 可能让 AgentLoop 对超大响应反复发请求。探针实测：

```
msg = HTTP 响应体超过上限: 已读取=5000000 字节, 上限=4194304 字节 (...调整)
shouldRetry(e, 0) = -1     ← 不重试，健康
is IOException   = true
```

**② 在途新增抽象是否与 OPEN-ITEMS §2.1 的立项要求一致**

`BoundedBodyHandlers`（184 行）提供了 `ofString()` + `maxBytes()` 系统属性接缝（非法值回退默认并告警，
与 `Timeouts` 同口径）、`DEFAULT_MAX_BYTES = 4 MiB`（与 `WebFetchTool.MAX_BODY_BYTES` 同量级）、
独立 `ResponseBodyTooLargeException`（带 `bytesRead()`/`maxBytes()` 与可读提示）。
**⚠️ 本节结论已由附录 B 的 A 路复核纠偏**：方向对、**限流真实落地**（实测 64MiB 响应在
读到 4097 字节时即抛、服务端仅写出 0.37%），但「**一次性收编**」**未做成** ——
抽象造出来了却只被测试调用，4 处旧 `private static` 有界读取一处未收编，
反而新增了第 6 个平行实现；`split(...,-1)` 二次复制仍在；三个契约靠
`mapping(...,→String)` 保持 `HttpResponse<String>` 类型不变而绕开（技术上正确，
但按立项字面是「未改」）。故 **§2.1 不能标「已修 / 根治」**，只能算
「rawPost 单点限流 + 一个待收编的抽象雏形」。另 A 路实测发现
**1 个 P1 真缺陷**（`Long.MAX_VALUE` 溢出让正常响应静默变空串，详见附录 B）。

两路独立只读复核（A 限流专项、B §2.13 收敛）**均已完成**，结论见附录 A / B。

---

## 5. 交付与建议

### 5.1 本轮结论

- 在途批次 7 工作**编译与测试健康**（2587 全绿），新测试断言充分、独立跑通。
- `OPEN-ITEMS.md` 作为单一挂账来源运作正常，两条 P0/P1 根治专项状态准确。
- **唯一明确缺陷是文档口径漂移**（三处状态行 + 权威清单 §0），且已定位到批次 5/6 的失守点。
- **未修改、未提交任何代码文件**；在途改动保持原样。

> **本节为交接复核当时（上午）的快照**：下面 §5.1~5.3 的判断与建议，已由同日下午的
> **收尾轮**逐条落实（见「收尾轮：缺陷已全部修复」）。原文保留不删，便于追溯。

### 5.2 给在途作者的建议（按性价比）

1. 提交批次 7 时**一并校准三处状态行 + `OPEN-ITEMS` §0**（当前 2560 → 2587 / 已提交 HEAD 数），
   并在批次 7 报告头部留一行校准说明。
2. 在 `OPEN-ITEMS` 维护纪律补一条：「校准『同步于』头部时须同步核对 §0 数字」，防再次自相矛盾。
3. 确认 §3.1「`rawPost` 超限语义」已选定并写进 `OPEN-ITEMS`（该项仍是**待拍板决策**，
   在途实现选了「报错终止」的话，状态应改为已定）。
4. 把 §2.1 / §2.13 在 `OPEN-ITEMS` 的状态从「未修」改为「✅ 已修(第7批)」并指向批次 7 报告。
5. 若 §2.1 真的一次性收编了 3 个契约 + 4 处有界读取，在报告里写明**没有新增平行实现**的证据
   （grep 结果），否则下批会按「疑似平行实现」再查一次。

### 5.3 后续批次

- 真正剩下的硬骨头只有 `OPEN-ITEMS` §1 两条：**P0 Job Object**（需扩权 `pom.xml`、定 Job 句柄归属、
  接受 90% 捕获率或改 `CREATE_SUSPENDED`）与 **P1 provider 相位取消空窗**（有效线索是
  「取消时从外部 `close(response.body())`」，307ms、中断标志干净，但需放开 `net/` 文件所有权
  并处理与 `IdleGuard` 两套机制叠加的生命周期）。
- 建议这两项**各起独立专项轮**，不要再塞进文档轮或挂账清零轮 —— `OPEN-ITEMS` §1 标题已写明。

---

## 收尾轮：缺陷已全部修复（2026-11-15 下午）

用户授权收尾在途批次 7。本轮把交接复核 + 两路附录发现的缺陷**全部落地**，并把在途 10 个改动一并提交。

### R.1 修了什么

| # | 缺陷 / 加固 | 修法 | 先红后绿证据 |
|---|---|---|---|
| 1 | **P1 `Long.MAX_VALUE` 溢出 → 正常响应静默变空串** | `net/BoundedBodyHandlers.java` 钳位改在 long 域再加一：`Math.min(maxBytes, Integer.MAX_VALUE-1L)`；类注释补「只封体积不封时间」边界 | 新增 2 例。红：`expected <{"ok":true,...}> but was <>`；绿：抽象 11 + 契约 3 = **14/14** |
| 2 | **中 `WARNED_MATCHERS` 并发告警竞态** | `tool/Hooks.java` 两个容器合并为 `ConcurrentHashMap<String, Optional<Pattern>>` + `computeIfAbsent`，把编译/告警/负缓存收成一次原子操作 | 新增 `HooksTest` 并发用例（32 虚拟线程 + `CountDownLatch` 起跑门）。**连续 3 次红、稳定 20 次告警**；修复后 Hooks 全族 **34/34 绿** |
| 3 | **文档口径漂移** | README(3 处) / SRS(1 处) / `OPEN-ITEMS` §0 统一校准到 **2593（2589 通过 / 4 跳过）**；头部改「同步于第 7 批收尾轮」；轮次改「第 1~7 批」；维护纪律新增「校准头部须同步核对 §0」 | 替换 8 处，逐处校验命中数 |
| 4 | **加固：响应体超限「不重试」从偶然变契约** | `WithRetry.shouldRetry` 开头按 cause 链查 `ResponseBodyTooLargeException` 短路返回 -1（深度上限 16 防成环） | 新增 `WithRetryTest` 用例。红：`expected <-1> but was <1107>`（消息伪装成 `Connection reset` 时被误判可重试）；绿：**38/38** |
| 5 | **加固：消除 `/model` 双端漂移 + 补 TUI 覆盖** | `Fullscreen.hModel` 改走 `Cli.providerForRun(name)`；`providerForRun`/`providerFactoryForTest`/`ProviderFactory` 提为 public（跨包 lambda 必须）；删 Fullscreen 里已无用的 `Providers` import | 新增 `FullscreenModelSwitchTest` 2 例，用「注入工厂是否被调用」做确定性断言（硬编码实现下必然为 false）；**2/2 绿** |
| 6 | **口径纠偏** | `BoundedBodyHandlers` 类注释「§2.1 根治」改为「rawPost 单点限流」并写明 4 处未收编 / split 仍在；`OPEN-ITEMS` §2.1 → ✅部分、§2.13 → ✅已修(有已知边界)、§3.1 → 已定②报错终止、§4 增本批收口行 | 与附录 B 实测结论一致 |

### R.2 验证

```
JAVA_HOME=D:/software/jdk-21.0.2 /c/tools/apache-maven-3.9.9/bin/mvn -B test
→ Tests run: 2593, Failures: 0, Errors: 0, Skipped: 4
→ All coverage checks have been met · BUILD SUCCESS
```

`2593 = 2587（交接基线） + 2（溢出） + 1（告警竞态） + 1（marker 契约） + 2（TUI）`，数量吻合。
自检 gate：**未删改任何既有测试断言**；新增 6 例均先红后绿（TUI 2 例为新增覆盖，其
「factory 是否被调用」断言能直接区分硬编码与可注入两种实现）。

### R.3 保留的已知边界（如实登记，不假装收口）

- **§2.1 未完全收口**：4 处 `private static` 有界读取未收编、`split` 二次复制仍在、
  新增 `readBounded` 暂为第 6 个平行实现（生产零调用）。`OPEN-ITEMS` §2.1 已标「✅部分」
  并列明前置，源码不再自称「根治」。真收口需先拍板 §3.1 再统一抽象 —— **独立专项**。
- **§2.13 收敛靠约定**：旧 public 签名仍可达、无 `@Deprecated` / 架构断言；TUI 测试经
  `hModel` 反射驱动，未走完整终端事件循环；`sessionStartFired` 幂等键 = 实例且无 reset
  （`/clear` 不重新 fire，与产品定义一致，属有意识取舍）。
- **`OPEN-ITEMS` §1 两条根治专项仍未动**：P0 Job Object、P1 provider 相位取消空窗
  —— 各自单独立项，不在本轮范围。

### R.4 本批交付物

- 生产代码：`net/BoundedBodyHandlers.java`、`net/ResponseBodyTooLargeException.java`（在途）、
  `tool/Hooks.java`、`llm/WithRetry.java`、`cli/Cli.java`、`tui/Fullscreen.java`、
  `mcp/HttpTransport.java`、`cli/SubAgents.java`（在途）
- 测试：3 个在途新类 + 4 个既有类追加方法 + `tui/FullscreenModelSwitchTest`（新）
- 文档：本报告（正文 + 附录 A/B + 收尾章节）、`docs/OPEN-ITEMS.md`、`README.md`、`docs/srs.md`

---

## 附录 A · B 路独立复核结论（会话级 Hooks 上移 / §2.13）

> 独立只读复核，7 组探针（真实 `Cli.run(-p)` 全链路、13 参 `runRepl` + `/model` 脚本、并发幂等、
> 共享可变状态、`WARNED_MATCHERS` 竞态、旧签名回归、loader 全局性）+ 定向测试 5/5 绿。
> 全程未改项目文件。

### A.1 §2.13 三个子项：**生产装配链上已 100% 收敛，但靠约定维持**

| # | 子项 | 结论 |
|---|---|---|
| ① | `/model` 重建主 loop 重复触发 SessionStart | ✅ 已收敛（顶层装配一次 + 实例级 CAS 幂等；探针 `/model` 脚本 load=1/fire=1） |
| ② | `Cli` / `Fullscreen` 的 `onUserPromptSubmit` 各自 `Hooks.load` | ✅ 代码已收敛，**但 Fullscreen 端零测试覆盖** |
| ③ | 每会话配置读取 2 次 → 1 次 | ✅ 已收敛（真实 `Cli.run(-p)` 实测 `loadCount=1`） |

旧 public 签名一字未动且仍可达，误用即回到 2 次（探针 Part7 实测 `loads=2`）；
`SessionHooksShareTest` 无一处 `Fullscreen` 触达。建议在收口记录里写成"已知边界"，
不要写"无条件 100%"。

### A.2 发现（按严重度）

**【中 · 真缺陷】`WARNED_MATCHERS` / `MATCHER_CACHE` 的 check-then-act 竞态**
`tool/Hooks.java:362-380`：`contains` → `compileMatcher`（内部告警）→ `add` 三步非原子。
本轮把 Hooks 实例跨 REPL/TUI/子代理/并行工具共享，并发度提高，使这个**既有**竞态稳定复现：
16 虚拟线程并发首次遇到同一非法 matcher，stderr "不是合法正则" 出现 **11~15 次**（承诺是 1 次）。
容器本身并发安全（24 线程混合 4 类事件异常 0、SessionStart=1），危害是 stderr 刷屏 + 重复编译。
**建议**：`ConcurrentHashMap<String, Optional<Pattern>>` + `computeIfAbsent` 把编译/告警/负缓存
收成一次原子操作（CHM 保证同一 key 的 mapping function 至多执行一次）。

**【中】Fullscreen 端零测试 + 双端漂移**
`Fullscreen.java:687`（onUserPromptSubmit 改用 `sessionHooks`）、`:1777/:1794`（两个 `newLoop`）、
`:1116`（`/model` 重注册）全被改了却无测试；`Fullscreen:1104` 的 `/model` 仍硬编码
`Providers.fromEnv(name)`，而 `Cli:932` 已改走可注入的 `providerForRun` → **TUI 的 `/model`
重建路径在当前测试设施下根本无法被假 provider 驱动**（无密钥必抛）。
**建议**：把 `Fullscreen:1104` 也改走 `Cli.providerForRun(name)`，补 `runAll(7参)` + `/model` 用例。

**【中低】旧签名仍各自 `Hooks.load` + fire**：`Cli:501/:1085/:476`、`Fullscreen:218/:277`、
`SubAgents:78/:86`、`AgentLoop:389/:477` 无 `@Deprecated`、无架构断言。生产调用点已逐个核实
不使用，但新装配点误用会静默退回 §2.13 未收敛态。建议加 `@Deprecated` 或静态断言。

**【中低】"先红后绿"未真正成立**：`SessionHooksShareTest` 依赖 `Hooks` 三个成员从包私有
放宽为 public（`tool` 包 / 测试在 `cli` 包），红阶段**整类编译不过**，不是实跑的红；
且 `repl()` 走旧 12 参 wrapper（自行 load），非 `Cli.run → interactive → runRepl(13参)`
真实顶层注入链。实现本身经探针验证是对的，**缺口在测试**。

**【低 · 有意识取舍，非回归】**：幂等键是实例且无 reset（`/clear` 不重新 fire，探针证实）——
与 `serve` 单 loop 串行、`/clear` 定义为"清空上下文"一致；共享实例不重读配置与
`/trust-hooks confirm` 的"下次启动生效"**完全一致**，且顺带消除了 TUI 每次输入重判信任门的
双端不一致（健康副效果）；`sessionStartCalls` 改为"真正触发次数"后恒为 1，对装配链重复
调用失去检测力（`SubAgentHooksReuseTest:33` 注释已过时）；静态全局 `loader` 是第 6 批已挂账项。

### A.3 与交接复核结论的关系

B 路**支持**本报告总体判断（在途工作健康、实现正确），但补充两点未覆盖的：
① **一个真缺陷**（并发告警竞态，被共享实例放大）；② **收敛的脆弱性**（靠约定 + TUI 零覆盖）。
这不改变"不碰在途代码"的处置，但**应写进给在途作者的建议**，并建议把 `OPEN-ITEMS` §2.13
标成「✅ 已修(第7批)，已知边界见批次 7 报告附录 A」，而非无条件收口。

### A.4 给在途作者的补充建议（Top 3，与 §5.2 合并看）

1. **补 TUI 端测试**（最优先）：`Fullscreen:1104` 改走 `Cli.providerForRun`，再补
   `runAll(7参)` + `/model` 脚本断言 `loadCount=1`/`sessionStartCalls()=1`。
2. **修 `WARNED_MATCHERS` 竞态**：`computeIfAbsent` 原子化，兑现 R548"只告警一次"承诺。
3. **给收敛加防护**：旧签名加 `@Deprecated` 或架构断言；如实标注"红阶段为推测"；
   在 `Hooks.sessionStartFired` 注释写明"实例 = 用户会话、不可 reset"。

---

## 附录 B · A 路独立复核结论（限流响应体专项 / §2.1）

> 独立只读复核：探针 4 组（chunked 64MiB、固定 CL 8MiB、5 种上限配置、畸形 CL）+ 定向测试
> 12/12 绿。全程未改项目文件、未提交。

### B.1 发现（按严重度）

**【P1 · 真缺陷】`Long.MAX_VALUE` 上限让正常响应被静默读成空串**
`net/BoundedBodyHandlers.java:169`：`int cap = (int) Math.min(maxBytes + 1L, Integer.MAX_VALUE);`
当 `maxBytes = Long.MAX_VALUE` 时 `+1L` 溢出为 `Long.MIN_VALUE` → `Math.min` 仍是它 →
`(int)` 得 **0** → `readNBytes(0)` 返回空数组 → **任何正常响应都被静默吞成 `""`**，
不抛异常、不告警。运维为"关闭限流"设一个超大上限是很自然的操作，结果全链路空响应，
且排障方向会被带到"JSON 意外结束"。
实测：上限 4096 / 2147483648 → 28 字节中文 JSON 完整；上限 `9223372036854775807` → **长度 0**。
**修法（一行）**：钳位改在 long 域再加一 ——
`long effective = Math.min(maxBytes, Integer.MAX_VALUE - 1L); int cap = (int)(effective + 1L);`
并补 `ofString(Long.MAX_VALUE)` 发小响应必须逐字返回的边界测试。**性价比最高的一条**。

**【P1 · 流程漂移】§3.1 未拍板即单方面定了接口形态，`OPEN-ITEMS` 零同步**
代码已按 §3.1 选项 **② 报错终止** 定死 `BodyHandler` 形态（超限抛 `IOException` + cause 链
marker + 默认 4MiB + 系统属性 `jcc.http.max.response.bytes`），但 `OPEN-ITEMS.md:80` 仍是
"待拍板"、`:60` §2.1 仍标"未修"、`git status docs/` 为空，而 `BoundedBodyHandlers.java:12`
却自称"§2.1 **根治**"。违反 `OPEN-ITEMS.md:4-6` 的"唯一权威口径 / 每批修完只改本文件"。
本报告 §5.2 建议 3/4 已独立指出。**该补**：§3.1 记一行"已定②"；§2.1 改
"✅ 已修(第7批，**rawPost 单点限流**)"但前置列如实保留"4 处未收编 / split 仍在"；
源码"根治"改"读取阶段限流"。

**【P1 · 立项验收未达成】"一次性收编"没做，反增第 6 个平行实现**
立项原文（§2.1 + 批次 3 报告）是"**先统一可复用抽象，再一次性收编**"，并点名
"4 处 `private static` 有界读取…复制一份就是平行实现"。实测：

| 位置 | 语义 | 收编 |
|---|---|---|
| `AnthropicProvider:731` / `OpenAICompatProvider:605` `readLimited` | 静默截断 | ❌ |
| `WebFetchTool:290` `readLimitedText` / `WebSearchTool:58` `readCapped` | 截断 / 截断+提示 | ❌ |
| `HeadlessHttpServer:180` `readBounded` | 超限 → 413 | ❌ |
| `net/BoundedBodyHandlers:167` | **超限即抛** | 🆕 本次新增，**生产零调用**（仅测试用） |

`rawPost:874` / `terminateSession:1031` 两处 `ofString` 已换 handler（2/2 无残留）；
三契约 `probeAndSend:575` / `handleResponse:893` / `doLegacyPost:822` **签名与逻辑一字未改**
（靠 `mapping` 保持类型不变而绕开，技术上正确且巧妙，但按立项字面是"未改"）；
`sseBody.split(...,-1)`（`:934`）二次复制仍在，只是被 4MiB 间接兜住。
作者 `:155-158` 已写明"未来若要统一 4 处…须先对齐 §3.1"——**是有意识取舍，不是疏忽**，
但与"自称根治"自相矛盾。建议二选一：(a) 承认本批只做单点限流，把收编写成后续专项登记；
(b) 先拍板 §3.1，给抽象加截断模式，收编 5 处并补一条零豁免源码扫描纪律测试。
**别停在"抽象造了但只被测试调用"的半成品**：`readBounded` 要么有生产调用点，要么降为 private。

**【P2 · 当前无回归，设计意图未落地】可判定标记生产侧零消费**
`ResponseBodyTooLargeException` 类注释宣称"让上层可靠区分响应体太大与网络断了"，但全
`src/main` **无任何** `catch`/`instanceof` 引用；mapper 抛 `UncheckedIOException` 后被 JDK
解包成顶层普通 `IOException`，marker 埋在 cause 链里，而 `WithRetry.shouldRetryNetwork`
只判顶层类型/消息、不遍历 cause。"不重试"目前是**脆弱的偶然**（依赖 message 恰好不含
那些英文关键词）。A 路独立复测：顶层 IOException / 裸 marker / `new IOException(marker)`
在 attempt 0/1 **全部 -1**，与本报告 §4 ① 探针一致 → **当前无回归**。
建议在 `WithRetry` 开头加 marker 短路、在 `rawPost` 解包后把 marker 提升到顶层。

**【P3 · 非本次回归】限流只封体积、不封时间**：畸形 Content-Length 下 `readNBytes` 会阻塞，
`HttpRequest.timeout()` 在 `ofInputStream` 收到响应头后不再保护 body 阶段（改动前
`ofString` 同样如此）。探针 D1/D2 是人为畸形 server，不计为缺陷；建议类注释如实标注
"仅防体积不防挂起"。

### B.2 确认健康（限流核心是真有效的）

- **边读边判、非全量入堆**：chunked 64MiB 响应、上限 4096 → **202ms 抛**，`bytesRead=4097`，
  服务端仅写出 **253952/67108864 字节（0.37%）** 即被关流；固定 CL 8MiB 同样 6ms 抛。
  OOM 风险被真正消除。
- 正常响应逐字不变（5 种上限配置，含中文 JSON）；三个契约零改动，无回归。
- `maxBytes()` 对 `abc/0/-1/12x/空格` 回退默认并告警、不缓存进 static final；用系统属性
  而非 `JCC_*` 环境变量，避开 `EnvVarDocDisciplineTest` 的双向清单校验（作者论证成立）。
- 两个新测试类**无零命中假绿**：`CountingInputStream` 确定性记录底层真实读取量并断言
  `<= LIMIT+1`（能当场抓住"改回 `readAllBytes`"）；`HttpTransportBoundedResponseTest` 断言
  `reportedRead <= 4096+64`（全量入堆 64KiB 会当场红）；`@ResourceLock(SYSTEM_PROPERTIES)`；
  无 sleep / 无 GC 采样。
- 异常类有 `serialVersionUID`、消息含已读/上限、`bytesRead()`/`maxBytes()` 结构化访问器。

**测试缺口**：超大上限用例、marker 被上层消费的断言、CL 与流长不一致用例、
`split` 是否消除、"4 处已收编"的源码扫描纪律测试 —— 均未覆盖，正是上述 P1 漏网的原因。

### B.3 一句话结论

在途改动**编译与测试健康、限流核心真实有效、未引入重试回归，可以交付**；但
**§2.1 未真正收口**（4 处旧实现未收编、反增第 6 个平行实现、三契约未改、split 仍在）、
**§3.1 未拍板即单方面定形态且文档零同步**，另有 **1 个 `Long.MAX_VALUE` 静默吞响应的 P1
真缺陷**。建议按 Top 5 收尾后再标"已修"。

### B.4 两路合并后给在途作者的 Top 5

1. **修 `Long.MAX_VALUE` 溢出**（B.1 P1，一行钳位 + 一个边界测试）—— 静默数据丢失，优先级最高。
2. **同步 `OPEN-ITEMS` 三处状态、把用词改准**（§3.1 记"已定②"、§2.1 标"单点限流"并如实保留前置、
   源码"根治"改"读取阶段限流"）—— 最低成本避免下批照旧文档误判。
3. **补 TUI 端测试 + 消除 `Fullscreen:1104` 双端漂移**（附录 A）；顺手修 `WARNED_MATCHERS` 竞态。
4. **把"不重试"变成契约 + 给"收编"一个明确收尾**（marker 短路；承认单点或真收口，别留半成品）。
5. **补测试缺口 + 如实标注边界**：超大上限、marker 被消费、畸形 CL（须 `Future.get(timeout)` 包
   `send`，否则测试自身会挂）、类注释补"只封体积不封时间"。
