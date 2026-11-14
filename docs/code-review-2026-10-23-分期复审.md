# 分期分批复审 · 2026-10-23(R533)

>
> **【挂账状态校准 · 2026-11-14 第 4 批】** 本报告正文的「未修 / 待定 / 挂账」是**当时快照**;当前状态一律以 [OPEN-ITEMS.md](OPEN-ITEMS.md) 为准。已核实的状态变化:
> - §6「复合命令判定收敛成唯一常量」→ **已做**(R539 新增 `CONNECTOR_CHARS`,`PermissionGate:289-308`)
>
> 旧正文原样保留,不作当前态使用。

> 独立第三方复审,不采信作者自述结论。范围:`910f767`(R532 收尾后)的全仓。
> 方法:每批先列**该批应该成立的不变量**,再逐个找反例;每个结论必须附代码位置或实测,
> 禁止凭印象。四批全部完成后汇总,发现 **1 个 P1**(已修)。

---

## 0. 四批划分与结果

| 批 | 范围 | 结论 | 产出 |
|---|---|---|---|
| **A** | 安全与权限面(工具标记 / 路径边界 / shell 豁免 / 子代理权限) | **1×P1 已修** + 1×P3 已修 | `PermissionGate.COMMAND_CONNECTOR` 补 `&` |
| **B** | LLM 协议面(两家 provider 流式 / 错误帧 / 协议字面量) | 无缺陷 | 三条高风险路径均有测试锚定 |
| **C** | 会话与状态面(Session 落盘 / UiState 并发 / Checkpoints) | 无缺陷 | 1 条结构性观察(锁约定) |
| **D** | 交互面(Cli/TUI help 覆盖)+ live 文档计数 | 无缺陷 | 1 条"差点误判"的方法记录 |

---

## 1. 批次 A:安全与权限面

### 1.1 核对的不变量与结果

| 不变量 | 结果 | 证据 |
|---|---|---|
| 路径型工具全部挂 PathSafety | ✅ | Glob/Grep(`subtreeContainmentFilter`)、RepoMap(`isInside`+`SKIP_SUBTREE`)、Read(`resolve`+`isInside`)、Edit/Write(`resolveInside`) |
| readOnly 标记与实际副作用一致 | ✅ | 14 个工具逐个对齐:写类(Bash/Edit/Write/Todo/Memory)均 false;Write 的 destructive=true |
| 子代理只能拿到只读工具 | ✅ | `SubAgents` 建**新** `ToolRegistry`,只 `registerIfAllowed` Read/Glob/Grep/RepoMap;角色文件不能扩权 |
| `GoalTool` readOnly=true 但会跑命令 | ✅ **不构成绕过** | 校验命令来自 `JCC_GOAL_VALIDATE_CMD`(环境变量,注释明确"模型不可注入");未配置时用 noop 校验器 |
| Bash 只读豁免的绕过面 | ✅ | 引号/`$`/POSIX `\` → 降级;`$( ` ``/`>`/`<`/`&`/`;`/换行 → `DANGEROUS_TOKENS` 拦;敏感路径 → 降级;复合命令拆段逐段裁决 |
| **allow/deny 规则的逐段复查** | ❌ **P1** | 见 1.2 |

### 1.2 P1:`&` 连接符绕过 allow 规则(免确认执行任意命令)

**根因**:`PermissionGate.COMMAND_CONNECTOR` = `&&|\|\||;|\||\n|\r` —— **只列了 `&&`,没有单个 `&`**。
`allSegmentsAllowedByRules()` 用它拆段,于是 `&` 连接的多条命令被当成**一整段**:

- allow 规则 `Bash(git status*)` + 命令 `git status & rm -rf build`
- 拆段 → 只有一段 `git status & rm -rf build` → 前缀规则命中 → **ALLOWED**(免确认)
- 同一缺口让 deny 侧漏判:`echo hi & rm -rf /tmp/x` 尾段命中 deny,却只落到 ASK(bypass 模式下即放行)

**为什么没被发现**:只读豁免那条路径已经由 `DANGEROUS_TOKENS`(含 `&`)拦住,但 allow/deny 规则走的是**另一套拆段逻辑**;现有测试只覆盖 `&&`,没有单个 `&`。

**修复**(先红后绿:先写复现测试确认失败,再改正则):

```java
// 之前
COMMAND_CONNECTOR = "&&|\\|\\||;|\\||\n|\r"
// 之后(&& 必须排在 & 之前:alternation 从左到右)
COMMAND_CONNECTOR = "&&|\\|\\||;|\\||&|\n|\r"
```

**复现证据**(先写测试,确认红):

| 用例 | 修复前 | 修复后 |
|---|---|---|
| `allowPrefixRuleDoesNotApproveAmpersandConnectedCommand`(`git status & rm -rf build`,allow=`Bash(git status*)`) | **ALLOWED**(应 ASK) | ASK ✅ |
| `ampersandConnectedCommandIsDeniedByTailSegmentRule`(`echo hi & rm -rf /tmp/x`,deny=`Bash(rm -rf *)`) | ASK(应 DENIED) | DENIED ✅ |
| 单段命中仍放行(`git status --short`) | ALLOWED | ALLOWED ✅(修复不误伤) |

### 1.3 P3:注释与代码不符(已修)

`COMMAND_CONNECTOR` 的 Javadoc 只解释了 `\r` 的必要性,没有 `&` —— 而代码里也没有。
已在注释中写明 `&` 的实测后果与 `&&` 的顺序约束,避免后人"看着注释觉得没问题"。

---

## 2. 批次 B:LLM 协议面

| 核对项 | 结果 | 证据 |
|---|---|---|
| Anthropic `input_json_delta` 累积 | ✅ | 注释记录 R515 修复(start 帧 `input:{}` 是占位符,不能当初始值);有 `AnthropicToolUseStreamingTest` 锚定,`input_json_delta` 在测试里真实出现 |
| **无参工具调用**(start 帧 `input:{}` 且无 delta) | ✅ | 同测试覆盖 `toolUseStream("toolu_05", "Read", "{}")` |
| OpenAI 无 `index` 的 tool_calls | ✅ | `OpenAIToolCallIndexlessTest`(202 行)专测;按 id 分界 + 合成索引自 1_000_000 起 |
| 两家 error 帧(HTTP 200 但 body 是 error) | ✅ 同口径 | Anthropic `case "error"` / OpenAI `chunk.path("error")` 均记录后抛结构化异常 |
| HTTP 非 200 | ✅ | 两家均 `statusCode() >= 300 → HttpStatusException`;重试在 Provider 外层的 WithRetry 接线 |

**结论:无缺陷。** 三条最有风险的协议路径(Anthropic 增量入参、无参调用、OpenAI 无 index)都有专门测试,不是"看起来对"。

---

## 3. 批次 C:会话与状态面

| 核对项 | 结果 | 证据 |
|---|---|---|
| Session 落盘原子性 | ✅ | 全量重写走 `tmp + ATOMIC_MOVE`;增量追加为 O(1),半行损坏由 resume 跳过 + 下次重写清除(已知取舍,注释写明) |
| UiState 并发 | ✅ | `addToolEvent` 自带 `synchronized(this)`;`appendAssistant`/`appendGoalLine`/`startWorker` 均在 `synchronized(state)` 内;`Layout.compose` 渲染也在同一锁 |
| 区块上限 | ✅ | `MAX_BLOCKS=200`,`appendBlock` 超出 `remove(0)`;`toolEvents` 上限 50 |
| Checkpoints 删除边界 | ✅ | `deleteRecursively` 走 `PathSafety`(R528 已改 `walkFileTree` + 锚定) |

**结构性观察(P4,未改)**:`appendBlock` **本身不加锁**,依赖调用方持锁;而 `addToolEvent` 自带锁。
两者约定不一致,未来新增调用点容易漏锁。属"约定一致性"问题,不是当前缺陷(5 个调用点全部在锁内)。
建议与输出槽抽象一起处理。

---

## 4. 批次 D:交互面 + live 文档

| 核对项 | 结果 | 证据 |
|---|---|---|
| TUI `/help` 覆盖全部命令 | ✅ | `helpText()` 由 `SlashCommands.ALL` 驱动;`HelpTextTest` 逐条断言 |
| **REPL `/help` 覆盖全部命令** | ✅ | 完整解析 `help(PrintStream)` 方法体:提及 28 个主名,**差集为空** |
| live 文档计数 | ✅ | README 中英 / SRS / 开发指南 均为 2404(本轮修复后为 2406) |

**方法记录(差点误判)**:核对 REPL help 时用 `grep … | head -50` 只看到前半段,
一度以为漏了 `/mode` `/history` `/init` `/theme` `/trust-*` 等 9 个命令。
改用完整方法体解析后 `help 缺失: []` —— **截断式查看 = 静默漏判**,与 2026-10-18 记的教训同源。

---

## 5. 验证

```
./mvnw -B verify → 2406 / 0 失败 / 0 错误 / 3 跳过   BUILD SUCCESS (56s)
All coverage checks have been met
BUNDLE 覆盖率 80.03%
```

定向:`PermissionGateTest` **34 例**(新增 2)全绿。

---

## 6. 结论

| 项 | 结果 |
|---|---|
| P0 | 0 |
| **P1** | **1**(`&` 连接符绕过 allow 规则,免确认执行任意命令)—— 已修 + 反向断言 |
| P2 | 0 |
| P3 | 1(注释缺失,已补) |
| P4/建议 | 1(`appendBlock` 锁约定不一致,未改) |

**这一轮的价值不在"扫了多少行",而在批次 A 找到了一个能免确认执行任意命令的真实入口** ——
它不在只读豁免那条已被反复加固的路径上,而在**另一条走 allow 规则的拆段逻辑**里。
两条路径共享同一个"复合命令"概念,却各自维护连接符列表,这才是漏的根本原因。

**建议**:把"什么是复合命令"收敛成 `PermissionGate` 内的唯一常量,
供只读豁免、allow 复查、deny 复查三处共用 —— 本轮只补了正则,三处仍各自引用同一常量
(`COMMAND_CONNECTOR` 与 `DANGEROUS_TOKENS` 仍是两份列表),下次仍可能只改一边。
