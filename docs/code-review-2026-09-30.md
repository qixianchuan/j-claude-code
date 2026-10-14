# 代码审查跟踪表(2026-09-30)

> **本文件的作用**:把审查结论落到仓库里,避免只存在于对话中而丢失。
> 状态图例:`[ ]` 待办 · `[~]` 进行中 · `[x]` 已修复 · `[-]` 复核后撤回(非缺陷) · `[!]` 需外部决策

## 概览

| 项 | 数量 |
|---|---|
| 严重 | 15(**全部已修复**,见下方) |
| 一般 + 建议 | 135(**进行中,分阶段处理**) |
| 提交 | 15 个 commit,`10263a1..8fc4ca9` |
| 测试 | 988 → 1017 全绿(新增 29 例,其中 17 例回归) |

### 严重项(已全部关闭)

| # | 问题 | 修复 commit |
|---|---|---|
| 1 | 旧 `.jcc/settings.json` 被空模板遮蔽,`deny`/`hooks` 静默失效 | `6381b12` |
| 2 | `WebSearchTool` 无上限读响应体 | `a4da40f` |
| 3 | `OpenAICompatProvider` 消息排序 | `[-]` **撤回**,协议要求如此 |
| 4 | Bash 只读豁免不查符号链接 | `1e4cc81` |
| 5 | `Hooks` stdin 写线程未 join | `d0e90d5`(复核后降级为一般) |
| 6 | `BackgroundTasks` 幽灵目录 | `9ec2d89`(复核后降级为一般) |
| 7 | `HttpTransport` 探测非 200 未关响应体 | `aa340ca` |
| 8 | `AgentLoop` observer 改写工具结果 | `c058adc` |
| 9 | `Session.resume` 全量物化 | `22a3ce4` |
| 10 | emoji 被丢弃/乱码 | `99eea4e` |
| 11 | 斜杠命令漂移 + 未知命令发给模型 | `8fc4ca9` |
| 12 | `HeadlessOutput` 按名配对 | `12a5806` |
| 13 | `build-native.bat` 硬编码个人路径 | `1a72566` |
| 14 | `Role.apiName()` 未指定 Locale | `ee122e8` |
| 15 | `WebFetch`/`WebSearch` 缺 `IdleGuard` | `d4fd7a1` |

**审查者自我更正记录**(重要,避免后来者误信):3 条严重项定级过高或错误 ——
第 3 条系**完全撤回**(OpenAI 协议要求工具结果必须独立成消息并紧跟 assistant tool_calls,
原实现正确);第 5、6 条复核后降为一般。详见各 commit message。

---

## 阶段 1:批次 12–15(测试 / 构建 / 文档 / 覆盖率)

### 批次 13 — 构建与发布脚本

- [x] **一般** `scripts/release.sh:35` 用 `grep -oP`,macOS/BSD grep 不支持 → 版本号解析为空,
      落到无版本目录且版本校验因空串是任意子串而恒通过。改用 POSIX `sed`。
- [x] **一般** `release.sh:66-71` jar 版本与 pom 不一致只 `echo 警告`,不失败 →
      可能发出版本号错误的包。改 `exit 1`。
- [x] **一般** `release.sh:74` 校验和生成失败被 `|| true` 吞掉,仍打印"发布完成" →
      交付空/坏校验和文件。改为失败即中止,并 `test -s` 兜底。
- [x] **建议** `native-build.log` 在仓库根(已 gitignore)。移到 `target/` 或加显式忽略项。
- [-] **建议** `dist/` 已有 0.4.0/0.5.0/0.6.0 快照,pom 已是 0.7.0,无 0.7.0 目录。
      README 状态块口径需与实际产物一致。
- [x] **建议** 把 `build-native.bat` 的 5 项前置条件提炼进 `开发指南.md` 一节。
      → **已加** `开发指南.md` §2.2「构建原生二进制的前置条件」:MSVC 工作负载
      (含"从 x64 Native Tools Command Prompt 启动"这条最省事的用法、
      `VCVARS64` 覆盖)、GraalVM JDK 21(强调**不是标准 JDK**,并给验证命令)。
      同时说明 Maven 已不再是前置条件。

### 批次 14 — 文档一致性

- [x] **一般** README 状态块"988 个用例全绿"错误 → 实测 988 是**总数**(986 通过 / 2 跳过)。
      **本轮尚未修改**(见阶段 2)。
- [x] **一般** "原生 exe 57.4MB"引用的是 **0.5.0** 产物(实测 `dist/jcc-0.5.0/jcc.exe`
      = 57,425,920 B),而状态块挂在 v0.7 上。
- [x] **建议** README 加"## 已知限制"小节 → **已加**(7 条,全部逐条对当前代码验证过,
      并单列一段"曾经存在、已修复"供对照)。验证过程中**发现自己差点把一条不实的限制
      写进文档**:`ARCHITECTURE.md` §8 声称"不支持复合命令拆分",而代码里
      `COMMAND_CONNECTOR` + `anySegmentDenied` / `allSegmentsAllowedByRules`
      明明已实现(round 28/340),`USAGE.md:223` 的说法才是对的。已修正 ARCHITECTURE,
      并把我自己那张表里抄错的表述一并改掉。
- [x] **建议** `USAGE.md` 补"命令 → 副作用等级"对照表 → **已加**,按"出事后的可恢复性"
      分三档(只读 / 可逆 / 不可逆),并点出三条容易踩的:`/cleanup` 默认只预演、
      `/trust-hooks` 两步制、`/goal` 是 while 循环调度器会连续多轮烧 token。
      (写 `/goal` 那条时先查了 GoalRunner 的 Javadoc,发现自己写的"子任务"属过度声称,
      改成有据的"连续多轮推进目标"。)
- [ ] **建议** 设置 `git config core.quotepath false`(`git ls-files` 输出转义序列,
      与 `Get-ChildItem` 看到不同文件名,人工核对困难)。


### 批次 15 — 测试基线与覆盖率

- [x] **严重** `PathSafetyTest.symlinkInsideCwdIsRejected` 在 Windows 上跳过
      → **本机无法创建符号链接**(实测 `UnauthorizedAccessException`,需提权)。
      已用 junction 方案为新测试绕开(`PermissionGateLinkEscapeTest` 6 例 0 跳过),
      **但原用例当时仍是暗的**。`[!]` 需查 CI 日志确认。

      > **更正(2026-10-13,notes/431)**:"恒跳过"的措辞**不准确**。本机该用例实测为
      > **flaky** —— 4 次全量跑里跳过 1 次,其余真跑并通过;独立 JVM 探针循环建链 25/25
      > 成功。即本机**有**符号链接权限,跳过与否取决于创建链接时的瞬时状态(根因未定论)。
      > 安全结论不变(两条越界路径各有稳定验证:junction 用例 + POSIX 侧),但措辞已更正。
      > 「查 CI 日志」这一外部依赖项因此不再必要。
- [x] **一般** README 声明"988 个用例全绿"与"988 用例,2 skipped"矛盾 → 已由实测判定,
      合并到上面那条一起改。
- [x] **一般** `mvn` 不在 `PATH` 且仓库无 `mvnw` → `pre-push-check.sh` 很可能从未在本机
      成功执行。**已修**:提交 Maven Wrapper(`mvnw` / `mvnw.cmd` /
      `.mvn/wrapper/maven-wrapper.properties`,钉死 3.9.11),并让 `pre-push-check.sh`、
      `release.sh`、`build-native.bat` 三处都优先用它。已实测 `mvnw.cmd -B -o test`
      1017 全绿。顺带修掉 `release.sh` 里硬编码的 `/f/environment/apache-maven-3.9.11`
      兜底候选(某台开发机的磁盘布局)。README 的构建/测试/门禁说明同步改用 `./mvnw`。
- [x] **一般** `pom.xml` 无 jacoco `check` goal / `<rule>` / `<limit>` → 覆盖率可静默回退。
      **已修**:加 `jacoco:check`,BUNDLE ≥ 0.75(实测 0.766)、PACKAGE ≥ 0.50(最差 tui
      实测 0.540)。已验证门禁真的会失败(临时把阈值调到 0.99,构建按预期变红)。
- [ ] **建议** 覆盖率最低的类。按"缺陷严重度 × 未覆盖量"排序补测,已推进一部分:
      - [x] `GoalRunner` **10.2% → 36.1%**(missed 291 → 207):新增 `GoalRunnerTest` 8 例,
            覆盖命令分派层(`/goal` 带参/裸命令、`pause`/`resume`/`stop`/`status`
            在无目标时的优雅降级)与可观测接口(`active`/`statusLine`/`progressTag`),
            并锁住构造器 `Math.max(1, maxIterations)` 的下限契约。
            选它是因为它是全仓最低覆盖的类,且是 REPL 里**唯一会自动连续跑多轮**的驱动
            (while + 迭代上限 + 熔断)—— 逻辑不轻却无用例守着,属"出事很难查"那类。
            剩余 207 条未覆盖集中在 `runLoop` 的循环体(需真实 AgentLoop 往返),成本高。
      - [ ] `Fullscreen` 24.9%(missed 2373/3158)—— 体量最大,且大部分是终端渲染分支,
            需 headless harness,暂缓。
      - [x] ~~`Providers` 43.5%~~ → **已覆盖 `sourceOf`**(新增 `ProvidersSourceOfTest`,6 例)。
            复核发现原"覆盖率低"里有一半是误判:`resolveModel`/`validateKey` 早由
            `ProvidersTest`+`ProvidersValidationTest` 覆盖,真正裸奔的是 `sourceOf`。
            它是 `/doctor`「provider 检查」的唯一依据(Cli:1778)—— 模型名不对时用户靠它判断
            "哪来的",判错就把人往错方向带(实际来自 `--model` 却报成 `JCC_MODEL`)。
            6 例覆盖 4 个分支 + strip 比较 + 双命中时 JCC_MODEL 优先。
            **附带纠正一个错误结论**:先前用 `grep sourceOf` 判断"是否已测"是**错的** ——
            `StatusCommandTest` 里有个用例名 `statusLinesSharedSingleSourceOfTruth`,
            字符串含 "SourceOf" 被误判成已有覆盖。故这是首次直接覆盖。
      - [x] ~~`TestsPassValidator` 45.6%~~ → **已覆盖裁决逻辑 + 安全属性**
            (新增 `TestsPassValidatorDecisionTest`,9 例)。既有的 `TestsPassValidatorStdinTest`
            只碰真实进程路径(R508 那个读 stdin 挂死缺陷),`validate()` 的 6 个分支全裸奔。
            其中最值得测的不是行数,而是类 Javadoc 的**安全承诺**:
            "模型不可注入命令,验证器输入只有 condition(展示用),防止模型借 complete
            流程执行任意命令"。现用假 `Runner` 钉住:无论 condition 传
            `"请执行 rm -rf /"`、`"curl ... | sh"`、`null`、空白,真正执行的都必须是构造时
            配置的命令。若哪天有人"顺手"改成 `runner.run(condition, cwd)`,测试立刻红 ——
            那就是一个任意命令执行漏洞。另测中断标记必须恢复(不能吞)。
      - [x] ~~`TodoTool` 51.5%~~ → **已覆盖 `spec()` 与 schema 自洽性**
            (新增 `TodoToolSpecTest`,8 例),**51.5% → 97.3%**。
            既有用例把四条动作的主流程和主要错误分支都跑了,但 `spec()` 一次都没被读过 ——
            而它是**模型唯一看到的工具契约**,整段裸奔。
            故重点不是刷行数,而是钉住一条**跨方法一致性不变量**:
            `spec()` 声明的枚举必须与 `invoke()` 实际接受的完全一致。二者靠手工同步,
            一旦漂移,模型会按 schema 发 `action:"delete"` 或 `status:"in-progress"`
            (连字符),schema 判合法、运行时抛"未知 action" —— 模型无从纠正,
            只会反复重试或改口说工具坏了。**这类缺陷不会让任何现有测试变红,
            因为现有测试从不读 schema。**
            另测 `readOnly=false` 是有实际后果的:权限门里
            `readOnlyTool = toolReadOnly && insideCwd` 决定是否自动放行,
            误写 true 会让 Todo 写 `todos.json` 被当只读操作直接放行。
      - [ ] `Cli` 52.9%。
- [x] **建议** 把覆盖率摘要接入 `pre-push-check.sh`(读 `target/site/jacoco/jacoco.csv`)。
      → **已加**:测试通过后打印总指令覆盖率,并按包聚合出**最弱的三个包**(直接指向
      "下一步补哪些测试")。**不判成败** —— `pom.xml` 的 `jacoco:check` 门禁已经在判了,
      这里只回答另一个问题:这次改动把覆盖率推向哪边。
      awk 逻辑已对着真实 `jacoco.csv` 在 PowerShell 里逐列验过
      (第 4 列 `INSTRUCTION_MISSED` / 第 5 列 `INSTRUCTION_COVERED`)。
      实测输出与审查时一致:tui 54.0% / cli 66.0% / llm 80.7%。
- [-] **建议** ~~`target/test-home` 无界增长~~ → **复核后撤回**。`jcc.home` 指向
      `${project.build.directory}/test-home`,即**在 `target/` 内**,`mvn clean` 会整体清掉,
      所以是有界的。实测约 20 轮 `mvn test` 累积 2.12 MB(≈100 KB/轮),属可忽略的噪音,
      不值得为它加清理逻辑。同理其中的 `audit.jsonl`(0.47 MB)不是缺陷 ——
      生产路径的 `PermissionGate.writeAudit` **已有**轮转(notes R502 / `DEFAULT_MAX_AUDIT_BYTES`),
      只是测试不触发轮转路径而已。

### 批次 12 — 测试套件总览

- [x] **一般** 多处测试修改全局 System property,当前未并行执行,开启并行后会泄漏状态。
      → **复核后调整了修法**。实测 10 个相关类都已在 `@BeforeEach`/`@AfterEach` 里
      保存并恢复(set/clear 次数基本配平),所以**顺序执行下并不泄漏**,原描述偏重。
      真正的风险是**潜在的**:System properties 是 JVM 全局的,一旦开并行,两个用例同时
      改同一个 key 就静默串味,而症状是"某个断言莫名失败",排查方向极易带偏。
      修法因此不是"加 try/finally"(已有),而是给这 10 个类加
      `@ResourceLock(Resources.SYSTEM_PROPERTIES)`:顺序执行下完全惰性(零行为变化),
      但若有人日后打开 surefire 的 parallel,JUnit 会让它们互斥执行而不是随机互相破坏。
      注解不是装饰,是保险。同时在 `pom.xml` 的 surefire 配置处写明**为何刻意不开
      parallel**,避免后人把它当漏配而顺手打开。

- [x] **一般** `LayoutTest.java:63-70` 重写了宽度算法,违反 `Layout.java:417-425`
      明确写下的"同源测试"原则。
- [x] **一般** `PermissionGateAuditTest.java:39-47` 是 `assertTrue(true)` 恒真测试。
- [x] **一般** 11 条严重缺陷完全无测试断言、2 条仅部分覆盖(严重项已修,测试已在各 commit 补;
      此条记录当时的基线)。
- [-] **一般** 20 处 `Thread.sleep`:经查均为轮询或真实延迟模拟,未发现固定等待型 flaky。
      **此项复核后可关闭。**
- [x] **建议** 16 个测试类各自重复实现本地 `HttpServer` 生命周期(合计 25 处
      create/start/stop)→ 新增 `src/test/java/dev/jclaudecode/testing/TestHttpServer`
      (AutoCloseable + text/json/redirect/context + url() 基址拼接),并**迁移 2 个文件**
      验证可行(`WebFetchToolTest` 9 例、`WebToolIdleGuardTest` 1 例,均通过)。
      另新增 `WebToolIdleGuardTest` 时我又一次手写了 HttpServer —— 这条建议确实成立。
      **刻意只迁 2 个而非全部 16 个**:一次改 16 个测试文件的重构,回归风险与 review
      成本都远高于收益,且其中 `HttpTransportIntegrationTest`(5 个 server)、
      `OAuthIntegrationTest`(3 个)、`McpPushConsumeTest` 需要手动控流/分块,本就
      不适合套用 helper(其 Javadoc 已写明该边界)。剩余 13 个作为后续按需迁移:
      `AnthropicProviderTest` `HttpStatusExceptionRetryIntegrationTest`
      `ImageAndThinkingTest` `ModelDiscoveryTest` `OpenAICompatProviderTest`
      `ProviderSeamTest` `StreamIncompleteTest` `HttpTransportIntegrationTest`
      `HttpTransportLegacyIntegrationTest` `McpPushConsumeTest` `OAuthIntegrationTest`
      `OAuthTokenManagerTest` `OAuthTriggerTest` `SseTailFlushIntegrationTest`。
      另注:`ModelDiscoveryTest` 至今**没有** stop(依赖进程退出回收端口),是这条建议
      想消除的真实疏漏。
- [x] **建议** `SessionSequenceAssert` 设计优秀但仅 3 个端到端测试使用 →
      所有 `runOnce` 测试应统一调用。
      **部分成立,已先补最关键的一半**:实际调用方是 4 个而非 3 个,且
      `AgentLoopBudgetTest.stopsWithBudgetExceededBeforeExecutingTool` 还用**手写断言**
      覆盖了预算熔断的 tool_use/tool_result 配对(所以最致命的孤儿场景并非裸奔)。
      而 `SessionSequenceInvariantTest` 7 个用例已对四条规则逐条做了反向验证。
      即统计偏保守,覆盖率比原描述好。**仍缺的**是 14 个 `runOnce` 用例里另有 10 个
      没调 `assertLegal`,其中 `MaxTurnsPromptTest` / `TurnCancelTest` /
      `AgentLoopToolPhaseCancelTest` 属截断/取消类路径 —— 正是最容易产出孤儿 tool_use
      的地方(notes/336 的永久 400 成因)。
      本轮做法:先把**约定**写进 `SessionSequenceAssert` 的 Javadoc(何时该调用、为什么
      截断类路径风险最高、现状为何不是裸奔),而不是机械补 10 处调用 ——
      10 处一行式断言不改变任何行为,却会让 diff 变脏、review 变难,且掩盖了
      "截断路径才是重点"这一事实。逐个补调用留作后续。
      **截断/取消路径已补齐并验证通过**:给 4 处高风险用例加上 assertLegal ——
      `MaxTurnsPromptTest`(max_turns=1,**此前只断言提示文案、完全没验不变量**)、
      `TurnCancelTest`(取消后续跑)、`AgentLoopToolPhaseCancelTest` 的两个用例
      (ESC 打断串行工具阶段 / ESC 打断阻塞中的工具)。实测全部通过 ——
      即"最易产出孤儿 tool_use 的路径"现已确认满足全部四条不变量,而非只是假定。
      余下 6 个非截断类 runOnce 用例未加(它们不经过截断路径,风险低)。
- [ ] **建议** 增强 `TestProvider`,消除至少 6 份相似脚本化 Provider 子类。

---

## 阶段 2:`cli/` + `tui/` 重新推导

覆盖率最低的两个包(65.8% / 54.0%),也是严重项最集中的两个包。
**注意**:批次 1–10 的一般与建议项已随对话压缩丢失,需对照**当前代码**(已含 20+ 个修复)
重新推导,不得凭记忆补写。

### 已修复

- [x] **一般(文档)** 项目提供的"提示词类"内容**完全绕过信任门**,而这个不对称此前
      没有任何文档说明。实测 `ProjectTrust.Kind` 只覆盖三项:`HOOKS`、`MCP`、
      `PERMISSIONS`。而以下三项零信任检查:
      - `Skills.skillSection(cwd)`(`Cli.java:477` 把技能清单注入系统提示;
        注:只注入 name/description/文件路径,**正文仍需模型再 Read 一次**才展开,
        这个设计确实削弱了一部分面);
      - `Skills.loadCommandDir`(`:65` 合并项目 commands)—— 输入 `/命令` 时
        `expandCommand` 会把**正文整段内联进用户消息**,这是最直接的一条;
      - `ProjectContext`(`:145` 直接 `Files.readString` 项目根 `JCC.md`)。
      后果是**提示词注入**风险,而非直接执行 —— 仓库能让模型读到精心构造的文字,
      但真要动手仍需过权限确认,且只读 Bash 免确认档已额外挡住符号链接逃逸与
      敏感路径(本轮 `1e4cc81` 修的就是这条)。
      **判定:不是代码缺陷,是可发现性缺陷** —— 分界线(可执行 vs 提示词)本身站得住,
      问题是用户 clone 前无从得知。修法是写进 README:新增
      "### 信任门覆盖不到的项目内容" 一节,用表格列清两类六项,并给出具体建议
      (陌生仓库里先别敲斜杠命令,或先读一遍 `commands/` 与 `JCC.md`)。

- [x] **一般** `UiState.blocks` 无上限且从不清理 —— 长驻 TUI 内存单调增长。
      `appendBlock` 每条用户/助手消息各调一次,`Fullscreen` 三处调用点,
      而全仓**没有任何** `blocks.clear/remove/removeIf`。更别扭的是**上下文压缩
      本该顺手收掉它却没收**:`Session.compact()` 会 `messages.clear()` 并重写
      transcript,`Fullscreen.onCompaction`(`:1224`)却只追加一行"已压缩"提示。
      结果是会话为省 token 已丢弃的旧消息,仍被 TUI 全量攥在堆里;用户往上滚动
      看到的内容也与实际会话状态对不上。
      修法:`appendBlock` 加 `MAX_BLOCKS = 200` 上限,与既有 `addToolEvent` 的
      50 条上限同款做法;滚动越界由 Layout 钳位,裁剪不影响"滚到底"哨兵。
      新增 `UiStateBlockCapTest`(4 例)锁定上限、保留最新、丢弃恰好最早 50 块。

### 已复核,判定不是问题

- [-] ~~方法级重复~~ 全仓逐方法比对:`Cli` 与 `Fullscreen` 仅 2 个同名方法
      (`connectMcp` / `shortSession`,且都是 4–48 行的薄包装)。重复不在方法层。
- [-] ~~`Locale.ROOT` 缺失~~ `cli/` + `tui/` 全量扫描 `toLowerCase()` / `toUpperCase()`
      / `format(`:**零命中**(批次 1 在 `Role` 找到的那处已修)。
- [-] ~~字符串 `==` 比较~~ 全量扫描:**零命中**。
- [-] ~~`HeadlessHttpServer` 鉴权可时序攻击~~ 已用 `MessageDigest.isEqual` 做常量时间
      比较,R504 注释明确说明了动机;且只绑 127.0.0.1、token 未配置直接拒绝启动、
      拒绝重复 start(否则旧 server + 旧线程池双双泄漏)、执行锁与生命周期锁分离
      (避免一次长 /run 让 stop() 阻塞到结束)。该类**无待办项**。
- [-] ~~`Fullscreen` worker 的异常处理~~ `:1269-1277` 正确:Interrupted/Exception 分别
      提示、`finally` 必清 `state.busy`。唯一可议:`catch (InterruptedException)` 未
      恢复中断标记(`Thread.currentThread().interrupt()`),但这是一次性 worker 线程,
      退出后即消失,**实际无害**,记此备查。

### 待办(改动大,未做)

- [ ] **建议** 命令分发重复:`Cli.run()` 内 42 处命令判定 + `Fullscreen.slashCommand()`
      **419 行**的 if 链,合计约 561 行近似分发逻辑。两侧命令名集合已由
      `SlashCommandParityTest` 守住(42:42 对齐),但**实现仍是两份**。
      根治办法是抽命令表 + 输出槽抽象(TUI 写 `state.notice`,REPL 写 `PrintStream`),
      属结构性重构,风险与 review 成本都高,单独立项。
- [ ] **建议** `Fullscreen` 覆盖率仅 24.9%(missed 2373/3158)—— 大量分支从未执行。
      本阶段的 `blocks` 上限缺陷能长期存活,正因无测试触及 `appendBlock` 的重复调用路径。
- [ ] **建议** `Cli.help()` 105 行的帮助文本内联在代码里;可考虑移成资源,
      但保留在代码里便于按条件裁剪,属口味问题。

## 阶段 3:`tool/` 重新推导(37 文件 / 7,354 行)

### 已修复

- [x] **一般(文档完整性)** 5 处 Javadoc 因"两块叠放"而被 javadoc **静默丢弃**。
      两块 `/** … */` 相邻时,javadoc 只认最后一块 —— 前面那块变成悬空注释,
      其中的设计理由与 `@param` / `@return` 在生成文档里**完全看不见**。
      逐处核实后确认 4 处为真缺陷(均已修),另 4 处为误报(见下):
      - `Cli.java` — 描述 `effortLine` 的整块文档(含 3 个 `@param` 与 `@return`)
        漂在 22 行之外,而 `effortLine` 自身**没有任何注释**。已迁回其声明前。
      - `Cli.java` — 一份**过时**的 `/status` 说明(notes/193)残留在
        `statusLines` 声明之外,而该方法已有更新的 notes/200 版本且更完整。
        属编辑残留,已删。
      - `AgentLoop.java` — 描述 Stop hook 出口的文档(含 `@param result` /
        `@return`)漂在 `finishTurn` 声明之外,该方法自身无注释。已迁回。
      - `AgentRoles.java` — 描述 `resolvePrompt` 的文档漂在 `resolveRole` 之外,
        该方法自身无注释。已迁回。
      - `ShellRunner.java` — `isWindows` / `outputCharset` 各有一处"散文块 +
        光秃 `@return` 块"叠放,散文被丢弃。已合并为单块。

### 已复核,判定不是问题

- [-] ~~无界增长的集合~~ 全量扫"长生命周期集合且无任何 remove/clear/removeIf":
      **零命中**。(阶段 2 在 `UiState.blocks` 找到的那类缺陷在 `tool/` 不存在。)
- [-] ~~走文件路径的工具绕过 PathSafety~~ 逐工具核实后**无遗漏**。
      ⚠️ 第一次扫描的结论是错的:我用 `\.path\("` 当"取路径字段"的特征,
      结果命中的是 **Jackson 的 `JsonNode.path()`**(JSON 字段导航),不是文件系统路径 ——
      `TodoTool` / `ToolSearchTool` 因此被误报。真正读文件路径的
      Read/Write/Edit/Glob/Grep/RepoMap 全部经 `PathSafety`,`BashTool` 那处已在
      `1e4cc81` 修掉。
- [-] ~~`ShellRunner` 命令拼接有注入风险~~ 命令以**单个 argv 元素**交给
      `ProcessBuilder`,不经二次分词;`sh -lc` / `powershell -NoProfile -NonInteractive
      -Command` 的选择理由都在注释里。`isWindows` 用了 `Locale.ROOT`(注释引阿里手册),
      `outputCharset` 处理了 JEP 400 之后的 `native.encoding` 细节并有回退。**无待办。**
- [-] ~~剩余 5 处"叠放 Javadoc"~~ 逐处确认均为**误报**:它们是紧邻的另一个声明
      (`Cli:809` `handleModelInput`、`Fullscreen:508` `slashCommand`、
      `AgentLoop:645` 常量 `POOL_SHUTDOWN_WAIT_MS`、`AgentLoop:1202` 字段
      `cancelRequested`、`TokenEstimator:48` 常量 `IMAGE_TOKEN_COST`)各自的单行
      文档,只是恰好紧贴在上一段 Javadoc 之后。格式合法,不动。

## 阶段 4:`llm/` `mcp/` `net/` `session/` 重新推导(38 文件 / 7,695 行)

**结论:未发现需要修的缺陷。** 这不是"没查",而是逐项扫过后确认现状正确。

### 全量扫描(零命中)

- 长生命周期集合无任何 remove/clear/removeIf → **0**
- `toLowerCase()` / `toUpperCase()` 未指定 `Locale.ROOT` → **0**
- 字符串 `==` 比较 → **0**

### 逐处核实,判定正确(附理由)

- [-] ~~`WithRetry` 网络重试无上限~~ **我最初判错了**。看到
      `shouldRetryNetwork`(`:111`)没有 `attempt >= 2` 上限,而同文件
      `shouldRetryHttp`(`:90`)有,以为网络错误会无限重试。实际上限在**入口**
      `shouldRetry(IOException, int)`(`:46`):`attempt >= MAX_ATTEMPTS(=3)` 直接
      返回 -1。5xx 那条更紧的上限是**按状态码分档的有意设计**(注释写了
      "最多 2 次重试,比限流更保守")。**无缺陷。**
- [-] ~~`Session.softDelete` 跨进程竞态~~ 目标名用毫秒时间戳,两次软删落在同一毫秒
      会撞名;但 `Files.move` 未带 `REPLACE_EXISTING`,撞名时**抛异常而非静默覆盖**,
      即失败是响的、不丢数据。实例 `synchronized` 只覆盖同 JVM,但跨进程场景下的
      表现同样安全。维持低severity 记录,不改。
- [-] ~~`OAuthCallbackServer` 缺少鉴权~~ 它不是鉴权型服务(一次性收 OAuth code),
      真正的防护是 **`state` 校验**(:83-89,notes/347 引 RFC 6749 §10.12 CSRF),
      且只绑 127.0.0.1、`close()` 幂等、`start()` 防重复启动。**设计到位,无缺陷。**

### 记录但**故意不改**的两点

- **查询串不做百分号解码**(`extractParam`,`OAuthCallbackServer:109`):拿到的是
  `getRawQuery()` 的原始值,若授权码含需转义字符会原样带回。按 RFC 3986,
  URI 查询里的 `+` 是**字面加号**,不是空格;而 `URLDecoder.decode` 会把它转成空格
  —— 用它"修"反而会破坏当前可用的路径。故维持原样。
  实际影响很小:主流授权服务器的 code 用 URL-safe 字母表,不含需转义字符。
- **`close()` 不会唤醒阻塞中的 `awaitCode`**:唯一的调用方 `OAuthTrigger.run()`
  用 try-with-resources,`close()` 在 `awaitCode` **返回之后**才执行,
  二者不并发,该情形**不可达**。属 API 健壮性备注,非现存缺陷。

### 顺带确认

- `SessionJanitor` 是本仓工程质量的上位样本:三条纪律(只删可证明是垃圾 / 新鲜度
  保护 / 失败不致命)各自带理由,`purge` 在扫描与删除之间**再校验一次**(TOCTOU),
  只读直接子目录、不跟随符号链接。**无待办。**
- `ShellRunner` 命令以单个 argv 元素交给 `ProcessBuilder`,不经二次分词(阶段 3 已记)。

## 阶段 4 之后:全审查完成

四个阶段的重新推导已覆盖 `cli/` `tui/` `tool/` `llm/` `mcp/` `net/` `session/`
共 106 个主源文件。剩余为 `root` 包(`Main` `JccPaths`)、`model/`(2 文件)与
资源目录,体量小且已在阶段 0/1 与严重项修复中覆盖。

## 阶段 5:待重新推导(构建 / CI / 脚本 / 文档)

---

## 外部依赖项(本机无法闭环)

- [!] 查 CI 日志中 `PathSafetyTest` 的 `Tests run` 是 3 还是 4。若为 3,该安全边界在所有平台
      都未验证,应优先处理(换镜像 / 开开发者模式 / 保留 junction 用例)。
- [!] `dist/` 69.52 MiB(0.4.0/0.5.0/0.6.0)是否已在 Gitee Releases 发布?
      未发布则删除**不可逆**(源码已到 0.7.0,无法重建历史版本)。
- [!] `~/.m2/repository` 6.4 GB 是否需要清理(仓库外的真正大头)。

---

## 阶段 6:覆盖率数字之外的排查(2026-10-01,e305787 之后)

### 起因:一个 bug 推翻了"覆盖率"作为主指标

补测时发现 `input_json_delta` / `thinking_delta` 在全仓测试里出现 **0 次**,
而这是 Anthropic 流式产出 `tool_use` 的**唯一**路径。`BlockBuilder` 覆盖率 41.7%,
已存在的 82 处 `"tool_use"` 命中全在**下游**(AgentLoop 直接构造对象)。

结果:一个让**所有** Anthropic 流式工具调用拿不到参数、能一路绿灯通过 1052 个测试的缺陷
(`e305787`)。**高覆盖率来自下游,盲区在上游装配处。**

由此确立后续排查方式:**不看覆盖率数字,找"关键装配点的协议字面量在测试里是否出现"。**

### 本轮扫描方法与结论

把生产代码的协议字面量(`input_json_delta` / `tool_calls` / `finish_reason` /
`prompt_tokens` / `cache_creation` / `[DONE]` ...)与测试引用逐个对撞,
再对全部 106 个生产类逐个统计测试引用数。

| 检查项 | 结论 |
|---|---|
| 全仓 0 测试引用的类 | **仅 2 个,均非缺陷**(见下) |
| `llm/EventStreamGuard` | 0 直接引用,但两处调用点齐全,且 `StreamIncompleteTest` 用 200 + text/html 覆盖了行为 —— 间接覆盖 |
| `mcp/Transports` | Javadoc 自陈 `IllegalArgumentException` 会穿透 `throws IOException`;查两处调用点(`Cli:851` / `Fullscreen:1440`)均为 `catch (Exception e)`,确实兜住 |
| `prompt_tokens`(OpenAI 侧用量) | 生产有解析、测试 0 引用。`UsageTracker` 本身有测试;缺口在 OpenAI 用量字段的解析,风险低,未补 |
| OpenAI 并行 `tool_calls` 交错归集 | 原先只测单 index 连续两帧 —— 补测后**实现正确**,无需改代码(`11bdc08`) |

**这一半的价值在于"排除"**:确认同类盲区里只有 Anthropic 那条是真 bug,
而不是"到处都有问题"。不扫就无法排除后者的可能性。

单 index 的 OpenAI 测试测不出交错串台 —— 只有一个累加器,串了也看不出;
而并行工具调用是本项目的对外卖点(README v0.7 特性),其真实形态恰是多 index 交错。

### 新增教训(已落 README 已知限制 / README.en / ARCHITECTURE §8)

- 覆盖率只说明"行被执行过",不说明"关键路径被验证过"。判定盲区要看
  **协议字面量 / 装配点**是否在测试里出现,而不是看类的百分比。
- 反过来,类名 0 引用 ≠ 缺陷:需区分**直接调用**与**行为被间接覆盖**。
