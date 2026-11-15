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

## 3. 独立发现：文档口径漂移（本轮唯一明确缺陷）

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
方向上符合「先统一可复用抽象，再一次性收编」。另派了两路独立只读复核
（A 路：三个契约是否都收编、是否形成平行实现、超限是否在读取中即中断；
B 路：§2.13 三个子项是否 100% 收敛、共享 Hooks 实例的线程安全与幂等边界），
**结论出来后作为附录追加到本报告**，不阻塞本次交付。

---

## 5. 交付与建议

### 5.1 本轮结论

- 在途批次 7 工作**编译与测试健康**（2587 全绿），新测试断言充分、独立跑通。
- `OPEN-ITEMS.md` 作为单一挂账来源运作正常，两条 P0/P1 根治专项状态准确。
- **唯一明确缺陷是文档口径漂移**（三处状态行 + 权威清单 §0），且已定位到批次 5/6 的失守点。
- **未修改、未提交任何代码文件**；在途改动保持原样。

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

> **附录 B（A 路：限流专项三契约 / 平行实现复核）**：独立复核仍在进行，结论回来后追加。
