# 第 8 批专家独立复核（Senior Developer）

> 复核对象：`20a7547`「review(批次8): 有界读取收口与并发生命周期」· 复核基线 **2617 全绿** → 修复后 **2622 全绿**
> 方法：**对抗式验证** —— 先写探针找反例，再下结论；不预设立场，不为交付编造缺陷。
> 结论：**发现 1 个真回归 + 2 处可维护性缺陷，均已修复并验证**；其余改动未发现回归。
> 当前态以 [`OPEN-ITEMS.md`](OPEN-ITEMS.md) 为准；本文的「基线 / 未修」均为复核当时快照。

---

## 0. 为什么还要复核一遍

第 8 批是「自己审自己」最容易出问题的类型：一次性改了 12 个生产文件、删掉 5 处旧实现、把读取语义集中到一个新原语上。全量测试绿只能证明「已有断言没被破坏」，证明不了「被替换的旧行为逐字保住了」。所以本轮不看测试数，专门找**旧实现与新实现的语义差异**。

复核四步：① 核对提交与编译告警 → ② 写独立探针找反例 → ③ 源码级状态机审计 → ④ 对发现的问题按「定位根因 → 一次性修复 → 重新验证」处理。

---

## 1. 四组独立探针（`ExpertProbe.java`，不依赖项目测试代码）

| 组 | 方法 | 结果 |
|---|---|---|
| A · SSE 逐行等价 | **30000 组随机模糊**（字母 / `\r` / `\n` / CRLF / `:` / 中文 / 多字节，长度 0~45，并混入真实 `event:`/`data:` 片段），对照 `split(...,-1)` 与 `BufferedReader` 两种喂行序列经 `SseFrameParser` 产出的事件列表 | **0 差异** |
| B · 5 处收编语义等价 | 把 HEAD~1 的 5 份旧实现逐字重写进探针，与新出口在 **5 个上限 × 12 种流长 = 240 组**上逐字节对照（含 `readDiagnostic` / `readStringAndClose` / WebSearch 截断提示 / 413 / payload 前 N 字节） | **0 差异**（但见 §2.1：这一组用的是「流会正常 EOF」的 ByteArrayInputStream，恰好漏掉不 EOF 的场景） |
| C · 原语极端边界 | `maxBytes ∈ {1, 4096, 2^31-2, 2^31-1, 2^31, Long.MAX_VALUE}` + 恰好等于上限 / 超 1 字节 / 非法上限 | 除探针自身两处断言写错外，代码全 OK；**`Long.MAX_VALUE` 不再静默返回空串**、无 2GB 分配 |
| D · 「多读一个字节」 | 构造「恰好 N 字节后既不 EOF 也不关闭」的流（`len==0` 按 `InputStream` 契约返回 0），对比旧 `readNBytes(N)` 与新出口 | **抓到真回归**：旧 `readLimited(800)` 立即返回 800 字符，新 `readDiagnostic(800)` 触发「探测第 N+1 字节」 |

> 探针 B 的教训值得记：240 组逐字节等价仍然漏了 D。**字节内容等价 ≠ 读取行为等价**；契约差异要单独构造「不 EOF 的流」才能暴露。

---

## 2. 发现与修复

### 2.1 【中 · 真回归】静默截断语义被强加了 `max+1` 探测

- **位置**：`net/BoundedReads.java` 的 `readDiagnostic` / `readStringAndClose`（第 8 批新增）。
- **根因**：第 8 批把 5 处实现统一到 `readAtMost`，而 `readAtMost` 用 `readNBytes(max+1)` 多读一个探测字节，目的是精确区分「恰好等于上限」与「超限」—— 这对「超限即抛」「413」「截断加提示」三条语义**必要**。但诊断文本 / 网页抓取只承诺「前 N 字节可用」，**根本不关心后面还有没有数据**，旧实现分别是 `readNBytes(max)` 与 `readNBytes(min(max, MAX_INT))`，读满即返回。
- **可达影响**：错误响应体恰好 800 字节、且服务端用 chunked 发满后挂住不终止时，旧实现立即给出诊断文本，新实现会为第 801 字节一直等到连接超时 —— `HttpRequest.timeout()` 在收到响应头后不再保护 body 阶段（第 7 批附录 B 发现 5 已写明）。属对异常/恶意服务端的鲁棒性退化。
- **修法**：新增 `readPrefix(InputStream, long, Charset)` —— 只取前 N 字节、**不探测、不判 capped**，钳位到 `Integer.MAX_VALUE`（不需要给 +1 留空间）；`readDiagnostic` / `readStringAndClose` 改走它。`readAtMost` 保持不变，三条依赖 `capped` 的语义不受影响。
- **测试**：`BoundedReadsPrefixTest`（4 例）用「第 N+1 字节被请求就抛 `IllegalStateException`」的流把差异变成确定性红，而不是会挂住 CI 的超时测试。修复前 `Tests run: 3, Errors: 2`（`探测了第 N+1 字节`），修复后 4/4 绿；探针 D 复跑也确认 `new readDiagnostic(800) returned 800 chars`。

### 2.2 【低 · 可维护性】两个独立的 256

- **位置**：`HttpTransport.PUSH_QUEUE_CAPACITY = 256`（private）与 `McpClient.DRAIN_PUSH_BUDGET = 256`（private）。
- **问题**：预算「与队列容量同量级」却写成另一份硬编码；将来只改队列容量，就会出现「预算 < 容量」—— 洪泛时每次 RPC 都消费不完一整轮积压。
- **修法**：`PUSH_QUEUE_CAPACITY` 改为包内可见，`DRAIN_PUSH_BUDGET` 直接引用它；`McpClientDrainPushBudgetTest.budgetMatchesPushQueueCapacity` 反射读字段断言两者恒等。

### 2.3 【低 · 可维护性】收尾超时是魔法值

- **位置**：`HttpTransport.flushGetStreamTail` 的 `offer(tail, 250, MILLISECONDS)`。
- **修法**：提为 `TAIL_FLUSH_OFFER_TIMEOUT_MS = 250`（包内可见），同一测试断言其为正 —— 防止有人改成 0 让它退化成「无条件丢帧」。

### 2.4 【低 · 文档】`CappedBytes.bytes()` 暴露可变内部数组

`public record` 的 accessor 直接返回 `byte[]`。为避免 4MiB 级响应再复制一份，这是**刻意的性能取舍**，不改代码；在 `@param bytes` 补明确警示「不要修改，需要独立副本用 `payload()`」。

---

## 3. 确认无回归（如实登记，不编造问题）

| 复核项 | 结论 |
|---|---|
| 编译告警 | `mvn -B compile`（非 `-q`）**BUILD SUCCESS，零 warning / deprecation / unchecked** |
| SSE 逐行迭代 | 30000 组随机模糊 0 差异；`HttpTransportSseLineIterationTest` 7 例绿 |
| 5 处收编语义 | 240 组逐字节 0 差异（EOF 场景）；`BoundedReadsTest` 7 例、`BoundedBodyHandlersTest` 11 例绿 |
| §2.3 清零迁移 | `finishTurn` / `finishCancelledTurn` **均不重置** `cancelRequested`；所有取消检查点（`:581/:620/:660/:756/:760/:862/:894/:903/:913`）在同一 `runOnce` 内共享同一标志；idle 取消仍是 `cancelCurrentTurn()` Javadoc 明写的既有口径。两条红线测试（按字段名反射读 boolean、下一轮清零断言）一行未改全绿 → **无状态机回归** |
| `flushGetStreamTail` 有界 offer | 队列有空位时尾帧照常入队；满队列 + close 有界返回；3 个相关回归类绿 |
| `drainPush` 256 预算 | 300 条有限推送分两次消费完、无丢失；无限供给有界返回 |
| 纪律测试 | `BoundedReadsDisciplineTest` 5 例、`AgentLoopTurnBoundaryCancelDisciplineTest` 1 例绿；新增 `readPrefix` 仍在唯一允许文件内，未触发「第 7 份平行实现」 |

---

## 4. 验证

| 项 | 结果 |
|---|---|
| 定向回归（12 个相关类） | **Tests run: 55, Failures: 0, Errors: 0** |
| 全量 `mvn -B clean test` | **Tests run: 2622, Failures: 0, Errors: 0, Skipped: 4** · BUILD SUCCESS · JaCoCo 门禁通过 · 01:57 min |
| 自检 gate | 既有测试文件 **0 行删除**；本轮仅 1 个既有测试类**纯新增 1 个方法** |
| 探针复跑 | D 组由 `new: BLOCKED` 变为 `new readDiagnostic(800) returned 800 chars` |

---

## 5. 交付清单

- [x] 修 `readDiagnostic` / `readStringAndClose` 的第 N+1 字节探测回归 —— 先红后绿，4 例钉住
- [x] `DRAIN_PUSH_BUDGET` 与 `PUSH_QUEUE_CAPACITY` 收敛为单一来源 + 恒等断言
- [x] 250ms 魔法值提常量 + 正值断言
- [x] `CappedBytes.bytes()` 可变数组警示 Javadoc
- [x] 30000 组 SSE 模糊 / 240 组语义等价 / 原语极端边界 / 阻塞差异四组探针
- [x] `OPEN-ITEMS.md` §0 数字与状态行同步校准
- [x] 全量测试（2622 → 2622 前后一致：本轮净增 5 例 = `BoundedReadsPrefixTest` 4 + `budgetMatchesPushQueueCapacity` 1）+ 提交 + 推送

**已知限制（不假装收口）**：探针 B 的 240 组等价只覆盖「流正常 EOF」；不 EOF 的行为由 D 组单独覆盖并已修复。`OPEN-ITEMS §1.1 P0 Job Object` / `§1.2 P1 ESC 取消空窗` 仍需作者拍板，本轮未动。
