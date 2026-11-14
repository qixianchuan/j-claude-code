# 分期分批复审 · 2026-11-01（R541）

>
> **【挂账状态校准 · 2026-11-14 第 4 批】** 本报告正文的「未修 / 待定 / 挂账」是**当时快照**;当前状态一律以 [OPEN-ITEMS.md](OPEN-ITEMS.md) 为准。已核实的状态变化:
> - §1.11 P2-9 `TestsPassValidator` 三口径、§4.5 P3-1 `AnthropicProvider` index、§6「JSON 转义待统一」→ **均已修**(R545 `Cli.jsonEscape` 单一出口 / R546 收口;本报告 §7 已补注)
>
> 旧正文原样保留,不作当前态使用。

> 独立第三方复审，**不采信作者自述结论**。基线 `3e9d458`（R540 收尾后，2460 测试全绿）。
> 方法沿用 R533/R518 的规矩：每批先列**该批应该成立的不变量**，再逐个找反例；
> 每条结论必须附 `文件:行` 或可复现实测，禁止凭印象。四批逐个交付，每批一次提交。

---

## 0. 四批划分与进度

| 批 | 范围 | 结论 | 状态 |
|---|---|---|---|
| **A** | 安全与权限面：`PermissionGate` / `PathSafety` / `ProjectTrust` / `Hooks` / `SettingsManager` / `BashTool` / `ShellRunner` / `Goal*` / `Web*` / `SubAgents` / `JsonSchemaGuard` | **P0×1 + P1×5 + P2×5 + P3×3** | ✅ 本轮全修 P0/P1 + P2 两项，余下入挂账 |
| **B** | 核心循环与工具执行面（`loop` + 工具执行/状态侧） | **P1×1 + P2×9 + P3×4** | ✅ R542 已修（P1+P2 全修、P3 全修） |
| **C** | LLM 协议 / 网络 / MCP 面（`llm` / `net` / `mcp`） | **P0×1 + P1×2 + P2×4 + P3×11** | ✅ R543 已修（P0/P1/P2 全修 + P3 中 4 项），余下入挂账 |
| **D** | 交互层与会话状态面（`tui` / `cli` / `session` / `model`） | **P1×4 + P2×5 + P3×9** | ✅ R544 已修（P1/P2 全修 + P3 中 5 项），四批复审已收尾 |

---

## 1. 批次 A：安全与权限面

### 1.1 核对的不变量与结果

| # | 不变量 | 结果 | 依据 |
|---|---|---|---|
| I1 | deny 压倒一切（不受 allow/bypass/plan/sandbox/只读豁免影响） | ❌ 命中判定可绕 → **P0-1** | `PermissionGate:545-556` 顺序对，`matchRule` 字面匹配可绕 |
| I2 | 同一实际资源必须得到同一裁决（先归一化再匹配） | ❌ 破 → **P0-1** | `PermissionGate:991-1043` + `AgentLoop:1524-1531` |
| I3 | 只读免确认豁免不得把 cwd 外/敏感内容喂给模型 | ✅ | 词法 916-935 + 真实路径 + shell-opaque；单个 `&`（R533）、引号遮蔽（R534）、`$HOME`（R519）回归通过 |
| I4 | 路径工具挂 PathSafety，insideCwd 取真实路径（含 symlink/junction） | ✅ | `AgentLoop:831-846`；junction 探针 `isInside=false`、`containedWalk` 未泄漏 |
| I5 | readOnly 标记与实际副作用一致 | ✅（一处偏离但被上游拦住） | `GoalTool:47-55` 见 §1.7 取舍 |
| I6 | 项目层未信任 ⇒ allow 忽略、deny 仍生效；hooks 未信任不执行 | ✅ | `SettingsManager:393-408`/`:204-220`，生产入口走真台账 |
| I7 | 子代理只能拿只读工具且无读侧后门 | ✅ | `SubAgents:96-103`、`:131 alwaysDeny()`、`:176-189` 只能收窄 |
| I8 | settings 写入必须原子且并发安全（损坏即 deny 层静默消失 = fail-open） | ❌ 破 → **P1-3 / P1-4** | `SettingsManager:500-510`、`Cli:2365` |
| I9 | 外联不得触碰内网/元数据，各出口口径一致 | ❌ 部分破 → **P1-2**，P2-10 | `WebFetchTool:237-247` |
| I10 | schema 校验"宁可漏报，不可虚报"（类注释自订） | ❌ 破 → **P1-5** | `JsonSchemaGuard:78` |
| I11 | hooks 只能加限制不能放行；进程须超时与双流排空 | ✅（Stop 语义错 → P2-11） | `AgentLoop:944-953`、`Hooks:306-354` |
| I12 | 规则形态非法必须可见（R451："规则悄悄不生效比报错更坑"） | ❌ 破 → **P1-6** | `PermissionGate:1014-1042` |

### 1.2 P0-1：deny 路径规则不做归一化，官方文档示例即可被模型零确认绕过

`matchRule` 对主值做字面 `equals/startsWith/matches`，而主值取模型原文（`AgentLoop:1524-1531`）。
实测（评审探针，`PermissionGate` 公开 API 直调）：

```
deny = ["Read(./.env)"]      ← USAGE.md:197 / srs.md:230 / notes/13:40 三处官方示例逐字如此
  ./.env        -> DENIED       唯一能命中的写法
  .env          -> ALLOWED      免确认读到 .env
  ././.env      -> ALLOWED
  sub/../.env   -> ALLOWED      未归一化的 ..
  <绝对路径>.env -> ALLOWED      模型最常用的写法
反向同样破：deny=绝对路径 × 传相对写法 -> ALLOWED
```

`.env` 正是 `PermissionGate:157-160` 自列的敏感凭证文件，`ReadTool` 除 cwd 边界外无 `.env` 特判，
**deny 是唯一防线**；`docs/代码审查报告-2026-09-13.md` §2.24 早已记录，`PermissionGateTest` 只测了
字面相同的 `./.env` 所以 CI 一直绿。Glob/Grep/RepoMap/Edit 同构。

**修复**：`PermissionGate.ruleTargets(tool, primary, cwd)` 为路径类工具（`PATH_RULE_TOOLS` =
Read/Write/Edit/Glob/Grep/RepoMap）展开"同一资源的全部合法写法"（原字面 + 归一化绝对 +
相对 cwd + `./` 前缀形态），**deny 与 allow 两侧对称应用**（避免"能绕 deny 却不能走 allow"）；
Bash 主值是命令串不参与扩展（复合命令另有拆段裁决）。非法路径只按原字面处理，不抛。

### 1.3 P1-2：CGNAT 判定位运算写反 —— 100.64/10 完全没挡，公网 100.128/191 被误拦

`WebFetchTool:246` 的 `(b[1] & 0xC0) == 128` 判的是 100.**128–191**；`/10` 的前缀位是 `01`，应为 `0x40`。
类注释 `:207-209` 明确承诺覆盖 CGNAT。100.64/10 是 Tailscale 默认地址池，开发机上直接指向同组内网服务。
→ 改 `== 0x40`，并补**纯函数边界表**测试（旧测试只有 169.254 与 allowPrivate，位错永远测不出）。

### 1.4 P1-3：`saveProjectAllow` 读-改-写无锁 + 固定 tmp 名

实测同一项目 8 线程并发 `saveProjectAllow` ⇒ **allow 只剩 1 条**（用户显式点的"永久允许"静默蒸发）。
固定 `<目标>.tmp` 更与本仓库自己的结论冲突：`WriteTool:86-88` 逐字写着 R523 教训"固定临时名会让并发
编辑同一文件的两个进程互相覆盖/撞 NoSuchFile，见 `PathSafety.uniqueTempSibling`"，`EditTool:269` 已改，
`SettingsManager` 漏改。跨进程（同项目开 REPL + `jcc -p`）时 A 的 `ATOMIC_MOVE` 可把 B 正在写的半截
tmp 移成正式文件 → 解析失败 → **该层规则（含 deny）全部未生效**（R508 防的 fail-open 从写入侧重新打开）。

**修复**：`writeAtomically` 改用 `PathSafety.uniqueTempSibling`（pid+nanoTime 唯一名）+ `CREATE_NEW`
+ `finally` 删孤儿；`saveProjectAllow` 的读-改-写整体进 `PROJECT_WRITE_LOCK`。
跨进程极端并发下仍可能少一条（方向保守，下次确认即补回），但**不会再产生半截文件**。

### 1.5 P1-4：`/theme` 落盘走非原子写，写的正是安全设置文件

`Cli:2365` 用 `mapper.writeValue(settingsFile.toFile(), root)` 直接截断 `.jclaudecode/settings.json`
（permissions/hooks 同一份文件），绕过了 R508 为该文件建立的 `SettingsManager.writeAtomically`。
同型：`ProjectTrust:197`（台账，损坏是 fail-closed，仅授权丢失，低一档）。
**修复**：`writeAtomically` 提为 public，两处复用。

### 1.6 P1-5：JsonSchemaGuard 对"JSON 后带尾随内容"虚报通过

`MAPPER.readTree(text)` 只读第一个值并忽略其后一切 ⇒ `{"a":1} 以上是结果` 判为通过，而消费点
（`Cli:958-969`）把含尾随文字的原文交给下游 JSON 解析：退出码 0 但产物不可解析，比直接报错更难查。
违反类注释自订的"宁可漏报，不可虚报"。**修复**：`createParser` 读树后断言 `nextToken() == null`。

### 1.7 P1-6：`*` 不在结尾的规则形态静默永不命中

`PermissionGate:1014-1042` 只有 `spec.endsWith("*")` 才走前缀语义，中间含 `*` 的 spec 落到 `equals`
→ 永不匹配。`deny=["Read(*.env)"]` 写了等于没写，用户零提示。**修复**：新增包内纯函数
`isMalformedWildcard(spec)` + 首次命中打一行 stderr 告警（含可用写法建议），与 R451 口径一致。

### 1.8 P2 两项（本轮顺手修，均属"机制两张表各改各的"同类根因）

- **P2-7** `AgentLoop.primaryValue` 的 switch 缺 `RepoMap`，而 `PATH_PARAM_FIELDS` 有它 ⇒
  主值恒 null ⇒ `RepoMap(src)` 这类**目录级 deny/allow 整体失效**（实测只剩整工具粒度）。
  补 case，并把该表纳入 `PathToolMechanismArchTest`（新增"两张表双向一致"用例，防复发）。
- **P2-11** `Hooks.stop()` 传 `""` 进 `matches`，而 matcher 是全串 `Pattern.matches` ⇒
  任何非空 matcher 对 `""` 恒 false ⇒ **带 matcher 的 Stop 钩子静默不执行**，与紧邻注释
  "恒按全部处理"相反。改为 Stop 不参与匹配，并修正注释归属。

### 1.9 历史坑回归（评审实测通过，作为修复基线）

| 坑 | 结果 |
|---|---|
| R533/R539 单个 `&` 连接符 | `git status & rm -rf /`、`git status; rm -rf /` 在 `allow=Bash(git status*)` 下均 DENIED |
| R534 引号遮蔽拆段 | 用例覆盖，`maskQuotedSegments` 不配对退回原文（fail-safe） |
| R519 shell-opaque | `cat $HOME/x` → 不豁免；`cat ./local.txt` → 豁免 |
| R538 plan 压过 bypass | plan 块在 `bypassAll` 之前 |
| R521/R523 junction 与真实路径 | `isInside(cwd, junction)=false`；`containedWalk` 不泄漏、`rawWalk` 会泄漏（证明防护在起作用） |
| P1-2 信任不对称 | 项目层 allow 被忽略而 deny 恒生效 |

### 1.10 设计取舍（评审确认不构成缺陷，不改）

1. **解释器 payload 穿透 deny**：`allow=Bash(bash *)` + `deny=Bash(rm *)` 时 `bash -c "rm -rf /"` 会放行
   —— 已作为 **ADR-003 开放问题**记录（"wrapper 剥离暂不实现"）。评审给的最小收窄建议（首词是解释器且带
   `-c/-e/-cmd` 时对内联体递归复查 deny）留待专门一轮，不在本批顺手改（会动到命令语义核心）。
2. **`GoalTool readOnly=true` 却跑命令**：命令只来自 `JCC_GOAL_VALIDATE_CMD` 环境变量，`condition`
   仅用于展示、`validate` 不读它；全仓 grep 确认**不存在 .env 自动加载** ⇒ "clone 一个仓库就让别人的
   goal 命令变成 RCE" 的链条不成立。
3. **`ACCEPT_EDITS` 分支不带 `&& insideCwd`**：正确 —— 区外写由 `PathSafety.resolveInside` 直接报错拦截，
   加 `&& insideCwd` 反而制造"先问一次、批准后照样报错"的假询问（R523 挂账 1 已定）。
4. **只读豁免对"不存在的名字"放过**：命令本身也读不出东西；真实存在的区外文件实测被拦（ASK）。

### 1.11 未修，入挂账（B/C/D 批一并权衡）

| 项 | 内容 | 为什么本轮不修 |
|---|---|---|
| **P2-8** | 每次 `new AgentLoop` 都 `Hooks.load + sessionStart` ⇒ 子代理每派发一次就重复跑 SessionStart 钩子（事件语义被稀释 + 进程放大） | 要把 `Hooks` 改为外层注入，动构造器与所有调用点（含测试），属接口面变更，单独一轮 |
| **P2-9** | `TestsPassValidator` 与 BashTool 三处口径不一致：超时只杀直系进程（`cmd /c mvn test` 的孙进程继续写工作区）、用 `Charset.defaultCharset()`、用 `cmd /c` 而非 PowerShell | 复用 `ShellRunner.newProcess` + `ProcessTree.killTree` 是明确修法，但会改 goal 验证行为，需配真机验证 |
| **P2-10** | `WebSearch` 缺 R502 那套逐跳 SSRF 复检（`followRedirects(NORMAL)` 且无 `assertPublicHost`） | 评审确认**不是模型可用的绕过**（主机来自环境变量、query 已 URL 编码）；建议与 WebFetch 共用 `SafeRedirects`，属重构 |
| **P3×3** | `WebSearchTool` 实体解码 `default -> " "` 吞撇号；`JCC_TRUST_PROJECT_HOOKS=1` 同时放开项目层 allow 而名字只提 hooks；`ProjectTrust:145` 注释与调用方语义相反（实际"空指纹→放行"） | 低风险，文档/命名类；P3-2 建议改名或加提示 |

---

## 2. 本轮改动与验证

**代码**（7 个主源文件）：`PermissionGate`（ruleTargets + 多写法匹配 + isMalformedWildcard + 告警）、
`WebFetchTool`（CGNAT 位掩码）、`SettingsManager`（唯一临时名 + CREATE_NEW + finally + 写锁，
`writeAtomically` 提 public）、`Cli.persistTheme` 与 `ProjectTrust.trust`（改走原子写）、
`JsonSchemaGuard`（尾随内容拒绝）、`AgentLoop.primaryValue`（补 RepoMap）、`Hooks.stop`（不参与 matcher）。

**测试**（**+9 用例**，逐条对应上面的缺陷）：
- `PermissionGateTest`：多写法矩阵（deny 6 种写法）、绝对↔相对反向、allow 与 deny 对称、非法通配形态
- `WebFetchToolTest`：`restrictedAddressBoundariesAreExact`（CGNAT 起止 + 公网段不误拦 + IPv6 环回/ULA）
- `SettingsManagerTest`：`concurrentSaveProjectAllowKeepsEveryRule`（8 线程 8 条全在 + 无固定 `.tmp` 残留）
- `JsonSchemaGuardTest`：`trailingContentAfterJsonIsRejected`（尾随文字 / 两 JSON 拼接 / 干净输出仍过）
- `PathToolMechanismArchTest`：`primaryValueTableCoversEveryRegisteredPathTool`（两张表双向一致，反射直测 private）
- `HooksTest`：`stopHookFiresEvenWhenMatcherIsNotEmpty`

**先红后绿**：`ruleTargets` 临时置空后复跑，新增的 2 条 deny 写法用例立刻红
（`deny 应覆盖写法: .env expected DENIED but was ALLOWED`），恢复后全绿 —— 证明用例真能抓到该缺陷。
另：本批修复过程中 `PermissionGateSurvivorTest.bareToolRuleAllowsNullPrimary` **变过一次红**
（裸工具规则 + null 主值因 targets 为空而失效），是 R482 既有不变量被我改坏，已修（null 主值保留一次匹配机会）。

**门禁**：`mvnw clean test` **2485 用例全绿（2481 通过 / 4 跳过）**、JaCoCo `check` 通过（BUNDLE ≥75%）。

**计数口径（实测拆解）**：HEAD `3e9d458` 口径 2460 → 工作区既有**未提交的在制品** +16
（`CliNonInteractiveRunTest`，即上一轮台账遗留 P2-7 的收口：`Cli` 的 `ProviderFactory` 缝隙 + notes/448）
→ 本批 A 批 +9 = **2485**。这 16 个用例不属于本轮产出，但**随本批一并提交收口**（否则 clone 后
跑出的数字与 README/SRS 的状态行不一致）；缝隙只改可见性不改行为，生产路径恒为 `Providers::fromEnv`。

**评审探针产物**：评审子在仓库外建的 `code\.review-probe\`（含一个指向 `outside\` 的 Windows junction）
已按"先删链接、再删目录"清理，未触碰仓库工作树。

---

## 3. 批次 B：核心循环与工具执行面（R542，2026-11-01）

范围：`loop/`（AgentLoop 全文 + 6 个协作者）+ `tool/` 的执行与状态侧（注册表/文件类/状态类共 23 个）。
结论：**P0×0 / P1×1 / P2×9 / P3×4**，本轮全部修完（含四项 P3）。评审做了 4 项实测取证。

### 3.1 会话协议面判定为干净（本批最重的风险面）

配对/顺序/取消保结果/压缩边界/steer 注入位序五处逐一核对，且带反向断言：

| 不变量 | 结果 | 证据 |
|---|---|---|
| tool_use↔tool_result 双向配对、结果紧邻调用、首条 user | ✅ | 写入点只有 `AgentLoop:538/586/616/619` + 回填 `:563`；出口 `backfillOrphanToolResults` 覆盖 budget/max_turns/中断 |
| `normalizeMessages` 不稀释配对（R518-1） | ✅ | `:1468` 的 `!isToolResultUser(last)` 拦住唯一可达形态，有直接反向单测 |
| 取消当前轮不丢已完成结果 / 并发批结果顺序=请求顺序 | ✅ | `:620-632` 先落盘再收口；`results[]`+`parallelIndex` 下标回填 |
| token 估算按码点而非字节（CJK 夹断） | ✅ | `TokenEstimator:110-125` + `TokenEstimatorTest:84` 反向断言 |
| Edit 的 read-before-write 与指纹口径 | ✅ | `EditTool:103-198` 锁内重读→指纹→替换→记录 |
| 后台任务超时杀进程树（R452/R462） | ✅ | `BackgroundTasks:162` → `BashTool.killProcessTreeByPid` |
| 子代理只能收窄（A 批 I7 复核） | ✅ | 无新增绕过 |

### 3.2 P1-1：`/diff <含 Windows 非法字符的路径>` 直接崩掉整个 REPL 进程

`ChangeDiff.normalize:178` 的 `Path.of(target.strip())` 落在 `try` **之外**，而 Windows 下
`Path.of("a*b")` 抛未检查的 `InvalidPathException`；`/diff` 分支无 catch（对照同文件
`/restore:1174-1179` 明确接了三类异常）、`runRepl` 只有 `finally`、`Main:48` 无兜底。
实测：`a*b` / `a<b` / `a|b` 全部 `THROW InvalidPathException`。触发面：模型给的路径常带 `*`/glob 片段。
→ **修复**：`Path.of` 挪进 try（catch `IllegalArgumentException` 已覆盖）+ `/diff` 补 catch 与 `/restore` 同口径。
这是 A 批 I8（工具层不得让未检查 IO 异常炸回合）在 **CLI 命令层** 的同源漏网。

### 3.3 P2 九项（全部已修）

| 项 | 位置 | 缺陷 | 修法 |
|---|---|---|---|
| P2-2 | `Checkpoints:132/384`、`BackgroundTasks:69/231` | 写入用 `%04d`、识别用 `\d{4}` 两张表：seq≥10000 时目录名变 5 位 → 对 `nextSeq/prune/list` 全不可见 → 之后每次写都算出同一 seq 并写进**同一个**目录（manifest 与 blob 互相覆盖）且永不回收 | `dirName()` 唯一出口 + 枚举放宽 `\d{4,}`（兼容存量） |
| P2-3 | `TodoStore:205` | 固定 `<目标>.tmp`（R523 同类漏网；`Cli:314` 与 `:1194` 各 new 一个 TodoStore，`synchronized` 只是实例级） | 改走 `PathSafety.atomicReplace` |
| P2-4 | `TruncateService:86` 及 7 处同形 | 按 char 下标截断把代理对劈成半个（实测 `encoderCanEncode=false`），而这段文本会作为 tool_result 发出 | `safeCut()` 回退整对；steer/preview/Grep/RepoMap/Bash/Memory/Todo 均改走 |
| P2-5 | `TodoStore:163-168` | R508 只管"解析失败"；`{}` 或条目 status 不识别时静默丢弃**不留副本**，下一次 writeAll 即抹掉用户清单 | 非数组根归入损坏；条目级丢弃则告警 + 留副本 |
| P2-6 | `EditTool:268-287`、`WriteTool:88-95` | 只在 writeString 失败时删 tmp，`Files.move` 抛 AccessDenied（Windows 目标文件被占用是常态）不清理 → 孤儿临时文件落在用户项目里，被 Glob/Grep 扫出来喂模型、脏化 git status | 新增 `PathSafety.atomicReplace/atomicReplaceFrom`（唯一出口，finally 清理） |
| P2-7 | `Checkpoints:323` | `/restore` 用原地截断式 copy，与本仓 R518 给 Write/Edit 立的纪律相悖；而它恰恰是"改坏了想退回"时走的路 | `atomicReplaceFrom`（先 copy 到唯一临时名再原子移动） |
| P2-8 | `AgentLoop:489/499` | `cancelRequested = false` 在 `prepareRequestMessages()`（可能触发十几秒的摘要压缩）**之后**；期间用户按"停止"只置标记（provider 相位无法投递中断）→ 被这行直接抹掉，整轮照跑 | 清零提前 + 压缩后重新检查 `cancelRequested`，命中则按 cancelled 收口 |
| P2-9 | `RepoMapTool:315` | 无条件 `readString` + `split`，方法签名正则对单行几十万字节的生成/混淆文件是 O(L²)；抛 `OutOfMemoryError` 时 `invokeTool` 只接四种类型 → **Error 穿透**、炸掉整轮并留孤儿 tool_use（绕过 notes/336 立的防线） | 整读前卡 4MB（与 GrepTool 口径一致） |
| P2-10 | `ChangeDiff:124` | 快照侧已按"manifest 可被篡改"加固，`/diff` 读"当前文件"一侧却是裸 `cwd.resolve`（实测 `../../Windows/win.ini` 能跳出工作区） | 改 `PathSafety.resolveInside`，越界条目跳过并标注 |

### 3.4 P3 四项（也已修）

- `TokenEstimator.usageRatio` 注释仍写"已知缺陷：OVER_LIMIT 不可达"，与 round 32 的实现/`@return`/测试反向断言全相悖 → 删掉（留着只会让下一个人在不存在的缺陷上"再修一次"）。
- `MemoryStore.INJECT_MAX_BYTES` 名字叫字节、实际比的是 `length()` → 改名 `INJECT_MAX_CHARS`（含测试同步）。
- `FileStateCache` 无上限（**R518 批次 2 台账记了、代码未落地**）→ 加 `MAX_ENTRIES=4000` + 插入序队列丢弃最旧。
- `lastToolDurationMs` 并发写会串号 → 注释固定住“展示层噪声，不影响结果/配对/裁决”的取舍。

### 3.5 重要教训：“台账记了 ≠ 代码做了”

P2-9（RepoMap 整读大文件）与 P3-3（FileStateCache 无上限）在 `docs/工程记录-迭代过程.md:921` 里记了
十几轮，代码一行没动；本轮派单时连我自己也把后者当成"已修"写进了历史坑清单。评审以代码为准驳回了该表述。
→ 往后的挂账项必须区分**已修**与**已记账**（已修 → 代码位置 + 用例；已记账 → 只写台账），否则后续批次会
反复信任一个不存在的防线 —— 这是"覆盖率不等于验证"的另一种形态。

### 3.6 改动与验证（R542）

**代码**（14 个文件）：`PathSafety`（+`atomicReplace`/`atomicReplaceFrom`/`moveInto`）、`TruncateService`（+`safeCut`）、
`ChangeDiff`、`Checkpoints`、`BackgroundTasks`、`TodoStore`、`MemoryStore`、`FileStateCache`、`RepoMapTool`、
`GrepTool`、`BashTool`、`WriteTool`、`EditTool`、`AgentLoop`、`TokenEstimator`、`Cli`。

**测试**（+7 用例，2485→2492）：`TruncateServiceTest.truncationNeverSplitsSurrogatePair`、
`CheckpointsTest.seqBeyondFourDigitsIsStillVisibleToNextSeqAndList` 与 `restoreLeavesNoOrphanTempFile`、
`TodoStoreCorruptTest` 两条异形用例、`ChangeDiffTest.normalizeNeverThrowsOnIllegalPathChars` 与
`escapedBaselinePathIsSkippedInsteadOfDumped`。

**变异验证（三处全红，证据存档）**：删 `safeCut` 回退 → `截断结果必须可被 UTF-8 编码 expected true but was false`；
枚举退回 `\d{4}` → `5 位目录必须被 nextSeq 看到，实际 seq=10000`；`Path.of` 挪回 try 外 →
`Unexpected exception thrown: InvalidPathException: Illegal char <*> at index 1: a*b`。恢复后 `mvnw test` **2492 全绿（4 skipped）+ BUILD SUCCESS**。

**挂账（B 批未修，需接口面变更或真机验证）**：`normalizeMessages` 与压缩后序列的**端到端**`SessionSequenceAssert`
用例（评审测试锚点 1/3，需构造必触发压缩的长会话）；ToolRegistry 重名覆盖维持现状（类注释已声明取舍，
当前注册源不产生重名）；A 批遗留的 P2-8/P2-9/P2-10 仍在台账。

---

## 4. 批次 C：LLM 协议 / 网络 / MCP 面（R543，2026-11-01）

范围：`llm/` 16 个、`net/` 3 个、`mcp/` 17 个（共 36 个文件）。结论：**P0×1 / P1×2 / P2×4 / P3×11**；
本轮修完 P0+P1+P2 全部以及 P3 中 4 项，其余入挂账。会话协议不变量的历史坑（e305787/R512/R517/R518-批次3/R491）
**全部回归通过**；`JsonRpcClient` 配对、stdio 双流/进程树、`McpProcessEnv` 只列名不列值、PKCE/state、
代理凭据掩码、R507 `sameOriginEndpoint` 均确认封住。

### 4.1 P0-1：Anthropic 扩展思考回传缺 `signature` → 开 `/effort` 后同会话第二轮起必 400且不可自愈

官方硬契约：“signature 是加密后的完整推理，多轮与 tool-use 回传时必须原样带回”。本仓把它整条丢了：

- `AnthropicProvider.applyDelta` 无 `signature_delta` 分支 → 落到 `default` 静默丢弃
- `ContentBlock.Thinking(String thinking)` 无该字段，`toJsonNode()` 只写 `{type, thinking}`
- 全仓 `signature` 关键字 **0 命中**（含测试）——删掉累积逻辑不会有任何用例变红
- 后果：第二轮请求体里的 thinking 块无 signature → `400 invalid_request_error` →
  `WithRetry` 对 400 返回 -1（不重试）→ **该会话内彻底不可用**（即 notes/386 已发布的 `/effort` 能力）
- 更阴险的是“看似能恢复”来自**巧合**：`Session.parseMessage` 的 switch 没有 `case "thinking"`，
  `--resume` 时思考块被静默丢弃——不能把它当拦截点（一旦有人补齐 Session 而不补 signature，
  缺陷会从“会话内失败”升级为“会话永久损坏”）

**修复**（四处同源，一批改齐）：`Thinking(thinking, signature)`（单参构造保留兼容）、
`toJsonNode` 仅在签名非空时写（**写空串会被服务端当成篡改拒绝**）、`BlockBuilder` 累积
`signature_delta`（并从 start 帧收已有签名）、`Session` 补 `case "thinking"/"redacted_thinking"` 使读写对称。
**P3-9（`redacted_thinking` 落 `default -> null` 被整块丢）属同一契约**，本轮一并修：
新增 `ContentBlock.Redacted(data)` 并原样回传。

### 4.2 P1 两项

- **P1-1** `McpTool.registeredToolName` 净化只做了一半：server 名截 40，**toolName 原样拼接且无 128 总长上限**，
  而同函数注释自己写着“不净化会让每轮请求 400 且不可重试”。server 声明的工具名常含 `.`/空格/中文/`:`
  （如 `GitHub: Create Issue`）——一旦接入就是每轮 400，而 OpenAI 侧网关宽容，表现为
  “同一个 server 在 OpenAI 能用、在 Claude 全线崩”。测试只用干净的 `echo` 做 toolName，两条都无覆盖。
  → 抽 `sanitizeIdentifier(raw, maxLen, fallback)` 单一实现，toolName 按 128 余量净化截断；
  注册/注销本就共用 `registeredToolName`，改完自动一致（不会重演 R539 幽灵工具）。
  **P3-6 同批修**：旧告警条件排除“同一个 server 内部”碰撞，而 toolName 现在参与净化使这类碰撞概率
  上升（`x.y`/`x_y`），现同/跨 server 两类都告警。
- **P1-2** `/models` 的 `URI.create`/`HttpRequest.newBuilder` 抛未检查 `IllegalArgumentException`，
  而调用方只 catch `InterruptedException`/`IOException` → BASE_URL 写成 `api.openai.com/v1`（缺 scheme）
  或含空格时 **REPL 进程直接退出**。同一方法的 JSON 解析分支早已为同样问题把 ISE 转 IOException，
  URL 分支是漏网的那一处 → 两处各自包成可读 IOException。（B 批“未检查异常不得炸穿”在本面的同族漏网）

### 4.3 P2 四项

| 项 | 位置 | 缺陷 | 修法 |
|---|---|---|---|
| P2-1 | `AgentLoop:540` vs `WithRetry:46` | 重试口径两张表：`WithRetry` 在 `attempt>=MAX_ATTEMPTS` 才返回 -1，而循环上界正是 `MAX_ATTEMPTS` ⇒ **末次失败仍为退避睡觉**（网关 `Retry-After: 30` 时用户白等 30 秒才拿到本可立即给出的错误） | 加“已无下一次请求则 break”；`MAX_TURN_DURATION` 不再被末次空等白吃 |
| P2-2 | `McpClient:457/498` | R508 的会话过期自愈只封了 `tools/call`/`tools/list`；`resources/read` 与 `prompts/get` 仍直调裸 `rpc.call` → server 重启/TTL 到期后这两个入口永久失败，且绕过 `lastError` 记账→面板显示“正常” | 改走 `rpcCall`（自愈+记账入口） |
| P2-3 | 本面 6 处 + `readLimited` | B 批 `TruncateService.safeCut` 同族漏网：Anthropic/OpenAI 错误体截 500、`HttpTransport` 截 `TRUNCATE_LIMIT`、`McpClient.recordError` 截 200、`OAuthFlow` 3 处截 200、`ModelDiscovery` 截 120 —— 错误消息在 MCP/OAuth 场景几乎必然含中文 | 全部改走 `safeCut`（`readLimited` 的按字节切属更底层同族形态，入挂账） |
| P2-4 | `OAuthCallbackServer:109` | 取 `rawQuery` 却**不解码**，而 `OAuthFlow` 发 token 请求时又 `urlEncode` 一次 → code 里的 `+`/`=`（Microsoft/Google/企业 IdP 常见）被二次编码（`abc%2Bdef`→`abc%252Bdef`）→ 永远 `invalid_grant`，表现为“授权页成功、CLI 一直失败”。旧测试 5 条用例的 code 全是字母数字 | 按 RFC 6749（form 语义）百分号解码一次，得**真实值**；下游 `urlEncode` 是手写 RFC 3986（`+`→`%2B`）→ 两侧口径合一；畸形序列退回原串不抛 |

### 4.4 P3 本轮顺手修的 4 项

- **P3-2** `HttpTransport.maybeOpenGetStream` 用 `catch (Exception)` 吞掉 `http.send` 的
  `InterruptedException` 且**不恢复中断位**（同文件另三处都做对了，单点口径漂移）→ 单独分支恢复标志；
  顺手把内联的关流代码抽成 `closeGetStreamQuietly()`（两处内联＝“新增分支容易忘了关”）。
- **P3-3** 同函数**被中断分支不关底层流**（超时分支做了）→ 违反其 javadoc 自陈纪律（“中断线程不足以
  唤醒阻塞在 socket 上的 readLine”）⇒ 连接泄漏；现与超时分支对齐。
- **P3-9** `redacted_thinking` 丢弃→随 P0-1 一并修（见 4.1）。
- **P3-11/P3-10 文档债**：`ContentBlock` 类注释仍写“当前上游 provider 不会产出该块”（早已在产出，
  正是“回传契约没被认真想过”的心理暗示来源）→ 重写；`Transports`/`HttpTransport` 把“IAE 穿透、
  调用方自行捕获”写成已知偏差，而两个真实调用方其实都拦住了 → 本批已把 `/models` 补齐（不再依赖该偏差）。

### 4.5 未修（入挂账，本批有意不动）

| 项 | 内容 | 为什么不改 |
|---|---|---|
| P3-1 | `AnthropicProvider:510` 注释说“index 缺失直接丢弃”，实现 `asInt()` 缺失即 **0** → 多块响应里网关省略 index 会把 block-1 的入参碎片静默拼进 block-0（工具拿到别人的入参） | 修法明确（缺 index 就跳过该帧 + 告警），但要改流解析主分支，与 P0-1 同文不同点，单独一轮更安全 |
| P3-4 | `rawPost` 硬编码 `Duration.ofSeconds(120)`，未走 `Timeouts`（同面还有 30s/60s/LEGACY_READ_TIMEOUT_MS/stdio 四个数字） | 一致性债，改前需确认服务端对长请求的真实上限 |
| P3-5 | OpenAI `role:tool` 无 `is_error` 字段，失败信号丢失（模型无从分辨“工具失败”与“成功但输出像报错”，倾向原样重试同一个坏调用） | 协议本身没这个字段（取舍合理）；建议的 `[tool_error] ` 前缀会改变提示词面貌，单独定 |
| P3-7 | legacy 握手不看 `event:` 字段；`SseFrameParser.feedLine` 在产出事件**前一行**就清了 `eventType`，所 `eventType()` 恒为空串（能力就位但 API 上不可用） | 后果有限（`sameOriginEndpoint`+`JsonRpcClient` 两道兜底把坏帧转成可读错误），但会把格式问题误报成“疑似凭据外发”的安全告警；需改 `SseEvent` 形状 |
| P3-8 | server 发起的请求（`sampling/createMessage`/`roots/list`/elicitation）带 id 但与本端不同 → 永久跳过且从不回错误 | 规范允许不实现；建议回 `-32601`，属能力声明层面变更 |
| 其它 | `readLimited` 按字节切 UTF-8（多字节字符尾部恒为 `U+FFFD`）；`recordError` 未过机密掩码（服务端 4xx 回显 `Authorization` 时会原样落终端） | 前者需先定字节→字符边界回退策略；后者建议与 `TruncateService` 合一个 `safeCut + maskSecrets` 组合入口（不逐处补） |

### 4.6 改动与验证（R543）

**代码**（11 个文件）：`ContentBlock`（Thinking+signature / 新增 Redacted）、`Session`（读写对称）、
`AnthropicProvider`（signature_delta 累积 + start 帧 + redacted + 错误体 safeCut）、
`OpenAICompatProvider`、`McpTool`（净化单一实现 + 128 上限 + 碰撞告警）、`McpClient`（rpcCall ×2 + safeCut）、
`HttpTransport`（中断位/关流/抽助手/safeCut）、`ModelDiscovery`（IAE→IOException ×2 + safeCut）、
`OAuthCallbackServer`（解码）、`OAuthFlow`（safeCut ×3）、`AgentLoop`（末次不空等）。

**测试**（+7 用例，2492→2499）：`AnthropicThinkingSignatureTest`（新建 4 例：累积/回传带 signature/
redacted 原样往返/无签名不写空串）、`McpToolRegistrationTest.registeredNameIsAlwaysValidAnthropicToolName`、
`ModelDiscoveryTest.missingSchemeBaseIsReportedAsIOException`、`OAuthCallbackServerTest.percentEncodedParamIsDecodedOnceNotTwice`。

**变异验证（3 处全红，证据存档）**：删 `signature_delta` 累积 → `expected: <SIGN-abc+=> but was: <null>` 与
`回传给 Anthropic 的 thinking 块必须带 signature expected true but false`；toolName 退回原样拼接 →
`注册名必须满足 [a-zA-Z0-9_-]{1,128}，实际: ______query.data: 全部`。恢复后 `mvnw test` **2499 全绿**（+JaCoCo 通过）。

**与 A/B 批的交叉**：评审已确认本面**无** `%04d` 双表、无固定 `.tmp`、无裸 `cwd.resolve`（`sameOriginEndpoint`
已带 scheme/host/port 三重校验）—— 即 A/B 批的三类收口在本面零命中；但 `safeCut`（P2-3）与
“未检查异常不得炸穿”（P1-2）两处确有同族漏网，已在本批补齐。

---

## 5. 批次 D：交互层与会话状态面（R544，2026-11-02）—— 末批

范围：`tui/` 7 个（含 `Fullscreen` 1691 行）、`cli/` 13 个（含 `Cli` 2300 行）、`session/`、`model/`。
结论：**P0×0 / P1×4 / P2×5 / P3×9**；本轮修完 P1+P2 全部与 P3 中 5 项。

### 5.1 不变量核对结果（本面重点）

| 不变量 | 结果 | 说明 |
|---|---|---|
| 进 alt-screen/raw mode 后**任何出口**都还原终端 | ✅ | `enterTuiMode` 与 `close()` 逐项配对，`close()` 在 try-with-resources 里必被调；审批协商两处（worker finally / 应答侧）已双向对齐 |
| 双前端命令面一致 | ❌ | `/compact`、`/models` 的 **catch 口径**两端不一致（P1-2）—— 现有 `CommandParityTest` 只拉平了 theme/historyNotice/usageNotice 四条，不含异常边界 |
| 一条输入不得崩进程 | ❌ | `/compact` 零 catch（P1-2） |
| 会话落盘原子性与不交错 | ❌ | 全量重写用固定 `.tmp` 且**不在 R517 的 sidecar 锁内**（P2-5） |
| 模型层读写对称 | 类型级 6/6 ✅，字段级 ❌ | `input` 缺失与 `content` 字符串形态两类不对称（P2-6/P2-7） |
| headless 输出转义完整 | ❌ | 默认 json 出口只转义三个控制符（P1-1） |
| 不读 cwd 外文件 | ❌ | `@` 展开无包含判定（P1-4） |
| TUI 内容不得把转义序列直写终端 | ❌ | 正文入口未净化（P1-3） |
| 信任门不可绕过 | ✅ | hooks/MCP 两步制成立；但 `commands/*.md` 无信任门且能触发 P1-4（已堵住入口） |

### 5.2 P1 四项

- **P1-1 默认 `--output-format json` 产出非法 JSON 且退出码为 0**：`Cli.escape` 只转义 `\\ " \n \r \t`，
  而 JSON 要求**所有** `U+0000–U+001F` 转义；工具输出带颜色（ESC）被模型复述后，CI 侧 `jq` 解析就炸。
  同仓 `HeadlessHttpServer.jsonString` 早已是完整实现（`c < 0x20 → \\u%04x`），本类 stream 路径也用 ObjectNode
  ——**同一个类里两种口径**。→ 默认出口改走 Jackson `ObjectNode`（消灭手写转义）。
  测试面铁证：原用例名字叫 `jsonEscapesControlChars…` 却只喂 `\n \t \r`（恰好是已处理的三个），
  **缺陷存在时全绿**。
- **P1-2 REPL `/compact` 零 catch**：同一个 `loop.fullCompactNow()`，TUI 侧接两层（`InterruptedException`
  + `RuntimeException`），REPL 侧一个都没接；而 `Main` 明确不做顶层兜底 → 用户按一次 `/compact`
  就丢掉整个交互会话。附带两个同族点：`/models` REPL 侧比 TUI 窄一档；`interactive()` 文案写
  “回到输入态”而行为是 `return 0`（至少先把话说对）。
- **P1-3 TUI 正文不净化 ESC → 终端注入**：`Layout.truncate` 对除 `\t` 外的 C0 一律丢弃，却把 ESC 当
  “已有转义序列”整段保留；REPL 侧每个出口都过 `Tui.stripAnsi`，TUI 侧只有工具结果行过了，
  流式正文/goal 行都没过。可行原语：`ESC[2J`（整屏被清而差分基准还在）、`ESC]0;`（改窗口标题）、
  **`ESC]52;`（写用户剪贴板）**。→ 修在内容入口（`appendAssistant`/`appendGoalLine`），不能改 `truncate`
  （它会连自家 SGR 配色一起废掉）。
- **P1-4 `@` 展开不判 cwd 包含**：`resolveSafely` 只 normalize，`@../../.ssh/id_rsa` 直接生效；
  放大链是项目 `.jclaudecode/commands/foo.md` 里写越界引用 → 用户敲 `/foo` 就在**无权限提示、
  无信任门（ProjectTrust 只管 hooks/MCP）、无告警**下把目录外文件灌进请求体（Skills 展开文本会
  二次进入 `@` 解析）。→ 归一化后判 `startsWith(root)`，越界按不存在处理并告警（与 A 批归一化口径对齐）。

### 5.3 P2 五项（均与 A/B/C 批同族）

- **P2-5 `Session.flushTranscript` 固定 `.tmp` + 全量重写不在锁内**（B 批 `PathSafety.atomicReplace` 收口的
  **最后一处漏网**）：跳进程两个 `--resume` 同会话会写同一个可预测临时名，各自 ATOMIC_MOVE → 交错发布；
  更早一步是 `cleanupStaleTmpFiles` 会删掉对侧**正在写**的 tmp → `NoSuchFileException` → `add()` 失败。
  R517 注释承诺的“拿不到锁即退化全量重写（宁慢不交错）”恰恰把落点交给唯一**没上锁**的路径。
  → 唯一临时名 + 两条路径共用 sidecar 锁（拿不到也照写，不阻塞对话）；命名仍含 `.tmp` 后缀，
  所以 `cleanupStaleTmpFiles`/`SessionJanitor` 判据无需改。**过程中踩到两条既有不变量**：
  行分隔符必须用系统值（“两条路径逐字节一致”）、空行列表必须产出 0 字节（否则 reset 后多一个空行），
  两条都被现有 `SessionResetTest` 抓红。
- **P2-6 `tool_use` 缺 `input` 字段 → 回写 `"input":null`**：`path()` 缺失时返回 MissingNode（既不 null
  也不 isNull），旧守卫漏它 → 正好写出 `withInput` javadoc 声明要防的形态；`--resume` 老会话后 400 不可重试。
- **P2-7 `content` 为字符串形态的历史行读成 0 块**：被 `normalizeMessages` 整条丢弃（静默丢历史且无告警），
  而同文件 `firstUserSnippet` 明确声称兼容该形态 —— 同一个类两个函数口径自相矛盾；顺带给未知块类型
  补告警（与坏 JSON 行同口径）。
- **P2-8 `Skills.homeDir()` 是“全局根只留一套”的最后一处漏网**（notes/379 已列为待收口症状）：只读 env
  不读 `-Djcc.home` → **用临时目录隔离的测试仍会读到开发机真实 `~/.jclaudecode`**，真实用户内容被注入
  被测会话的系统提示词；用户改 `jcc.home` 也是“搬家只搬一半”→ 改走 `JccPaths.globalAssetDir()`。
- **P2-9 “只为拿长度/contains 就无界整读”**（B 批体积阈值同族）：`/doctor` 读整个 settings.json 只为
  `.length()` → 改 `Files.size`；`/sessions find` 对每个会话 `readString` 后 `contains`（长会话 transcript
  可到百 MB，循环里 OOM 打死 REPL）→ 改流式逐行 + 20000 行上限。

### 5.4 P3 本轮修的 5 项

`HttpTransport` 中断位与关流（随 B 批同族）、`Layout.compose` 对 `tokenStatus` 两种判空口径（null 即 NPE 打碎渲染）、
`AgentRoles.parse` 的 `indexOf('\n')== -1` 会把 frontmatter 泄进 body 当指令注入、`ContentBlock` 类注释“四个 record”
与 permits 已不一致两轮（改为六个含 Redacted/Image 并补 Thinking/Redacted 语义）、本面 4 处裸 `substring` 改走 `safeCut`。

### 5.5 未修（入挂账）

逐命令“不崩进程”矩阵测试（需先给 `runRepl` 开一个可注入 seam）、`UiState.appendBlock` 锁约定入 javadoc、
`permRequest`/`busy` 非 volatile（已被 dirty+state 锁拦住，属口径不一致而非缺陷）、`Session.summaryLine`
走列表时带删除副作用且整读、`InputHistory` 无上限、`Keys` CSI 注释与实现不符（实测未触发）、
`Doctor:215` 直读 `System.getenv` 破坏可测口径、`SlashCommandParityTest` 里一条“源码 grep 伪断言”。

### 5.6 改动与验证（R544）

**代码**（12 个文件）：`HeadlessOutput`（Jackson 出口）、`Cli`（/compact /models catch、/sessions find 流式、
previewForExport、interactive 文案）、`AtMention`（cwd 包含 + safeCut）、`Fullscreen`（两处入口 stripAnsi +
shortText）、`Session`（rewriteTranscript + thinking/textual/未知块）、`ContentBlock`（MissingNode + 类注释）、
`Skills`（全局根单一出口）、`Doctor`（Files.size）、`AgentRoles`（frontmatter 边界）、`Layout`（tokenStatus）、
`ProjectContext`（safeCut）。

**测试**（+4 用例，2499→2503）：`HeadlessOutputTest.jsonEscapesEveryControlCharNotJustThree`、
`AtMentionTest.mentionPointingOutsideCwdIsNotExpanded`、新建 `SessionFieldSymmetryTest`（input 缺失/字符串 content）。

**变异验证 4 处全红**：退回手写拼接 → `json 行不得出现裸 ESC: {…"text":"aBCDEF"}`；去掉 `startsWith` → 越界展开；
去掉 `isMissingNode` → `缺失 input 必须规约成空对象`；去掉 textual 分支 → `字符串 content 必须读回…expected 1 but was 0`。
恢复后 `mvnw test` **2503 全绿（4 skipped）+ 覆盖率门禁通过**。

### 5.7 收尾补丁（R545）：本批留下的一个死尾巴

D 批把默认 json 出口改成 Jackson 后，复查发现一个真实遗留：**`Cli.escape`/`jsonString` 在 `src/main` 已零调用，
但仍留着“只转义 `\n \r \t` 三个控制符”的不完备实现，而且 `CliHelpersTest` 有 4 条用例给它背书**
（那 4 条恰好只测这三个字符）——下一个调用者会不知不觉踩回 P1-1；而 `HeadlessHttpServer.jsonString`
是第三份口径（实现倒是完备的）。这正是本批结论里点名的同类问题：**收口只做了调用点，没拆掉旧口径**。

→ 新增 `Cli.jsonEscape` 作为全仓唯一实现（完整 `U+0000–U+001F` 转义），`escape`/`jsonString`/
`HeadlessHttpServer.jsonString` 全部委托（后者保留自己 `null → 不带引号的 null` 语义）；
测试补 `jsonEscapeCoversEveryControlChar`（2503→2504），因此 **§6 挂账中的“JSON 转义待统一”一项已闭环**。

**本补丁过程中我自己引入并被门禁抓到的两个错**（如实记）：① 在 javadoc 里写 `\uXXXX` 样例 ——
Java 词法层会**连注释一起**展开 Unicode 转义，直接编译失败（已改为不含转义引导符的描述式写法）；
② 新测试方法缺 `throws Exception`。两者都是先跑门禁才发现，不是先想清楚再写。

---

## 6. 四批复审收尾结论

**可宣告结束**：四个面（安全权限 / 循环与工具 / LLM·网络·MCP / 交互与会话）均已逐文件评审并各自提交，
累计 **P0×2 + P1×10 + P2×22 + P3×23** 发现，本会话已修其中 P0 全部、P1 全部、P2/P3 按同族收口原则批量处理；
测试 2460→2512（含 §5.7 收口补丁与 §7 自查回修），全部门禁绿。

**但评审提出一个结构性前提，已写进工程记录纪律**：四批的同族漏网（共 18 个点位）都指向同一件事 ——
**纪律写在调用方 javadoc 里，却没有“全仓单一出口 + 反向断言”兜住**。因此后续必须把以下入口当作
不可绕过的单一出口维护（新代码不得再写自己那份）：
`PathSafety.atomicReplace`（原子写）、`TruncateService.safeCut`/`safeTail`（截断）、Jackson `ObjectNode`/
`Cli.jsonEscape`（JSON 转义，R545 已收为单一实现）、`JccPaths.globalAssetDir`（全局根）、
`Tui.stripAnsi`（内容入口净化）、`PathSafety.resolveInside`+`ruleTargets`（路径边界与写法归一化）。

> **已落地（R546，不再是“考虑”）**：`SingleExitDisciplineTest` 按行扫描 `src/main` 源码，
> 命中四条禁令中任一裸写法即 `mvn test` 失败（首跑扫出 5 处存量，二跑扫出 `TestsPassValidator.tail`
> 的尾部截断）。**未进纪律的**：全局根不得自读 `JCC_HOME`、内容入口必须 `stripAnsi` ——
> 这两条形态不具可判定性（需语义理解），仍靠评审与 §4.6 清单守。

---

## 7. 收尾轮（R546，2026-11-02）：清两项优先挂账 + 把纪律钉成机制

### 7.1 两项挂账已修

- **C 批 P3-1**：`AnthropicProvider` 读流帧下标用 `data.path("index").asInt()`，而注释写着
  “index 缺失的增量直接丢弃” —— 字段缺失时 `asInt()` **静默返回 0**，于是网关省略 index 时
  后一个块的入参碎片会被拼进第一个 `tool_use`：工具拿到别人的参数，且不报任何错。
  → 新增包内 `requireIndex(data)`：非数字/缺失一律返回 -1（丢弃）+ 首次告警；两个分支均改走。
- **A 批 P2-9**：`TestsPassValidator` 与 BashTool 三口径不一致 —— 自己拼 `cmd /c`（而 Bash 走
  PowerShell）、用 `Charset.defaultCharset()`（中文 Windows 控制台实际按 OEM 代码页输出）、
  超时只 `destroyForcibly` 直系（`cmd /c mvn test` 的 mvn/java 孙进程继续跑、继续往工作区写文件）。
  → 全部改为复用 `ShellRunner.newProcess` / `ShellRunner.outputCharset` / `ProcessTree.killTree`，
  并删掉因此失效的本地 `shellPrefix`（不留死代码）。

### 7.2 纪律机制化：`SingleExitDisciplineTest`（本轮真正的产出）

把 §6 那句“不得再写自己那份”变成能执行的断言：对 `src/main` 做源码扫描，四条规则（注释行不参与判定）：

| 禁止的裸写法 | 应走的出口 |
|---|---|
| `writeValue(...toFile())` | `PathSafety.atomicReplace`（写字符串后原子移动） |
| 拼接固定 `<目标>.tmp` | `PathSafety.uniqueTempSibling` |
| 展示/发送用 `substring(0, N) + "…"` / `"[truncated]"` | `TruncateService.safeCut` |
| `Charset.defaultCharset()` | `ShellRunner.outputCharset()` |

**它首跑就抓出 5 处存量漏网**（不是我人工找到的）：`Session:823`、`BackgroundTasks:221`、`Hooks:296`、
`PermissionGate:459`、`ToolSearchTool:141` —— 全是 B 批“截断收口”当时没盖到的展示文本；
另发现 `Checkpoints` 的 **manifest 仍用 `writeValue(toFile)`**（B 批只改了 restore）→ 已改原子写。
本轮结束后四条规则均为绿（= 全仓无存量裸写法）。

规则刻意保持**可判定、低误报**：全仓有 50 处 `substring(0, `，但绝大多数是结构性切分
（`substring(0, colon)` 这类），只抽“截断 + 省略号/截断标记”的展示语义切法。
`/init` 那两处 `Files.writeString` 看过上下文后**刻意不改**（在 `!Files.exists` 分支里，只创建不覆盖），
避免为改而改。

### 7.3 过粗的自查：我自己写了一条“假保护”用例并被它自己的变异验证拒掉

本轮先写的 P3-1 用例是 SSE 夹具式的：往 block-0 入参中间插一帧缺 index 的碎片，断言“入参里没这东西”。
**先红后绿没做到** —— 施加变异（去掉早退、退回 `asInt()`）后用例仍是绿的，即使 `clean` 重编译也一样：
Jackson “取第一个 JSON 值 + 忽略尾随内容”把差异掩盖成一份看起来正常的入参。
这正是本批结论里点名、也写在 README 专章里的形态（用例名字像断言、实为跑通），只不过这次是**我自己写的**。
→ 改为直接钉 `requireIndex` 的语义（包内可见 + 纯函数用例），变异验证立刻红：
`缺 index 必须返回 -1 … expected: <-1> but was: <0>`；原因与教训写进了用例注释。

### 7.4 验证与影响

`mvnw clean test` **2509 全绿（2505 通过 / 4 跳过）+ JaCoCo check 通过**（+5 用例：纪律测试 4 条 + requireIndex 直测）。
挂账状态：C 批 P3-1 与 A 批 P2-9 从台账挂账转已修；“JSON 转义待统一”已在 R545 闭环；
A 批 P2-8（Hooks 改注入）/P2-10（WebSearch 逐跳复检）、B 批端到端 `SessionSequenceAssert`、
D 批逐命令“不崩进程”矩阵（需先开 seam）等仍在台账。
