# 分期分批 Code Review · 第 6 批：§2.7「Hooks 外层注入」专项

> 日期：2026-11-15
> 基线：`f0f6aa9`（第 5 批）· 2568 测试全绿 → **2570 全绿**
> 主题：`OPEN-ITEMS.md` §2.7 —— 四批独立复核 §6② 挂账、作者明确说"改构造器会动所有调用点，单独一轮"的那一轮
> 结果：核心挂账消除；**public 构造签名零改动**、安全语义零改动、headless/serve 全路径覆盖；**5 条遗留如实登记**

---

## 0. 问题

```
loop/AgentLoop.java:412  this.hooks = Hooks.load(this.cwd);      // 每个 AgentLoop 构造都读两层 settings.json
loop/AgentLoop.java:414  this.hooks.sessionStart("agent-loop");   // 每个都触发 SessionStart
cli/SubAgents.java:124   new AgentLoop(...)                       // 每个子代理 → 重复一次
```

`SessionStart` 的语义是「**agent 会话启动时**」（`Hooks.java:93-98` + `HooksNewEventsTest`），子代理是同一会话内的子任务，不该重复触发。**串行派发 3 个子代理 → 触发 4 次；并发 4 个 → 5 次**（先红实测数据）。同时每次都重新加载两层配置、构造 runner。

另外 `Cli:1045` / `Fullscreen:653` 每次用户输入都 `Hooks.load(cwd)` 做 `onUserPromptSubmit`，也是重复加载。

---

## 1. 方案：最小注入（保留全部现有签名）

| 动作 | 说明 |
|---|---|
| `AgentLoop` 新增 **11 参数 public 构造**（= 现有 10 参数 + `Hooks sharedHooks`），语义「复用外层实例、不 load、不 fire SessionStart」 | 现有 9/10 参数两个 public 构造**一字未动** |
| 14 参数总构造的实现抽到 `private` 核心构造（14 参数 + `Hooks` + `boolean fireSessionStart`） | `null/true` = 自行 load+fire（原行为）；`sharedHooks/false` = 复用+跳过。**所有构造器汇流到唯一装配出口**，无第二套平行实现 |
| `SubAgents` 构造时 `Hooks.load(cwd)` **一次**作为会话共享实例，每个子 loop 走注入构造复用 | 绝对路径已对齐原子 loop，保证事件 JSON 的 `cwd` 与 hook 进程工作目录不漂移 |
| `Hooks` 只加两个**纯观测接缝**（可替换 load 工厂 + `sessionStart` 同步计数） | 生产控制流零变化 |

### 为什么不选另外三个方案

| 备选 | 否决理由 |
|---|---|
| **SessionStart 触发点上移到顶层入口** | 要改 `Cli.run`/`resumeHeadless`/`resumeSession`/`runRepl`/`Fullscreen` 全部装配链，逐一证明 headless/serve/resume/interactive 不漏 fire，改动面大。而"主 loop 构造即 fire"天然覆盖全部入口（都走 `newLoop`），无需举证 |
| **设计提示原话「SubAgents 从外层 AgentLoop 拿 hooks」** | 装配顺序决定 `registerTaskTool`（建 SubAgents，`Cli:363`）在 `newLoop`（建主 loop，`:372/:378`）**之前**；interactive 主 loop 更在 `runRepl` 内部（`:1042`），`/model` 还会重建（`:1314`）。拿不到稳定引用，除非全局 holder 或调整全部调用点。改用等价的「外层提前加载一次 → 内层注入复用」，语义一致且不动调用点 |
| **`Hooks.load` 按 cwd 全局缓存** | 静态全局状态与项目「surefire 共用 fork JVM、测试间必须隔离」纪律冲突；`--serve` 长驻多请求、同 cwd 多会话边界不清。显式注入比隐式缓存可靠 |

### `Hooks` 并发共享安全性（主审独立复核 + agent 双重确认）

**可安全共享**：`rules` / `cwd` / `starter` 全 `final`，构造后只读；`HookRule` 是 record；`MAPPER` 是 `static final ObjectMapper`（配置完成后只读并发安全）；各事件方法只构造**局部** `ObjectNode`/`String`，生产 `runShell` 每次新建 `Process` + 局部 `StringBuffer`；唯一可变的 `MATCHER_CACHE`(`ConcurrentHashMap`) / `WARNED_MATCHERS`(`newKeySet()`) 都是并发容器；`sessionStart` 的 fire-and-forget 线程只捕获不可变规则列表 + 局部 payload。新增并发测试用 4 个虚拟线程真实并发派发验证。

---

## 2. 改动清单

| 文件 | 改动 |
|---|---|
| `loop/AgentLoop.java` (+70/−2) | 14 参数总构造改为委托 `this(..., null, true)`；新增 11 参数注入构造；新增 `private` 核心构造作唯一装配出口；`:477` `sharedHooks != null ? sharedHooks : Hooks.load(cwd)`；`:479-481` `if (fireSessionStart) sessionStart(...)`。原 `:319`/`:349` 两个 public 构造签名与实现不变 |
| `cli/SubAgents.java` (+12/−1) | 新增 `private final Hooks hooks`，构造末尾 load 一次；`subLoop` 改走注入构造。**`Approver.alwaysDeny()`、只读四件套、角色前缀、R523 越界读修复整段注释原样保留**；5 参数 public 构造与 6 参数 `RoleProviderFactory` 测试接缝签名未动 |
| `tool/Hooks.java` (+36/−0) | 新增 `sessionStartCalls`(`AtomicInteger`)、可替换 `loader` 工厂 + 包私有 `setLoaderForTest`（与 `Cli.providerFactoryForTest` 同款纪律，注明用毕复原）；`load` 委托 `loadInternal`（原方法体原样搬移）；`sessionStart` 入口同步计数 |
| `tool/SubAgentHooksReuseTest.java`（新增 151 行，2 例） | 见 §3 |

**未改**：`cli/Cli.java`、`tui/Fullscreen.java`、`docs/`、`net/`、`mcp/`、`llm/`。

---

## 3. 测试：确定性观测，不赌时序

关键是**注入"始终返回同一个计数 Hooks 实例"的 load 工厂**，让主 loop、SubAgents、每个子 loop 在测试里拿到同一实例：

- **SessionStart 恰好一次** → 数 `Hooks.sessionStart()` **方法入口的同步调用次数**（`sessionStartCalls()`），而不是数 fire-and-forget 线程里的 starter 命令（后者得赌时序）。构造期是否触发本就是同步事实。
- **不重复 `Hooks.load`** → 数 load 工厂的同步调用次数，断言"派发 N 个子代理前后计数不增长"。
- 两个断言都是同步计数 `assertEquals(before, after)`；并发用例用 `newVirtualThreadPerTaskExecutor()` + `Future.get(10, SECONDS)` 有界等待，**不用 sleep**。
- `loader` 是 static 全局接缝，`@AfterEach` 传 `null` 复原（全量 2570 全绿证明未污染同 JVM 其它用例）。

**先红后绿**（红阶段只加测试 + 观测接缝，生产逻辑一字未改）：

| 阶段 | 结果 |
|---|---|
| 红 | `2 run / 2 Failures`：串行 3 子代理 `expected <1> but was <4>`；并发 4 子代理 `expected <1> but was <5>` |
| 绿（定向组合 10 类） | `87 run / 0 Failures`，`SubAgentHooksReuseTest` 2/2 |
| **全量** | **2570 / 0 / 0 / 4 skipped**，BUILD SUCCESS，`All coverage checks have been met` |

`2570 = 2568 + 2`，数量吻合。headless(`-p`)、`--serve`、resume-headless、interactive(`runRepl`)、Fullscreen 两处 `newLoop` 都走原 public 构造链 → 核心构造 `(null, true)`，触发且只触发一次 SessionStart；这些路径若派发 task，子代理一律走注入构造跳过 fire。主 loop 的 `preToolUse`/`postToolUse`/`stop`/`preCompact` 接线未动。

---

## 4. 诚实的遗留（**没有假装 100% 收敛**）

| # | 遗留 | 性质 |
|---|---|---|
| 1 | **`/model` 切换会重建主 loop**（`Cli:1314` / `Fullscreen:1072`）并重注册 TaskTool（`Cli:1316` / `Fullscreen:1081`）→ 会**再触发一次 SessionStart**、主 loop 与 SubAgents 各再读一次配置 | 本轮之前的既有行为。验收标准「与派发多少个子代理无关」严格满足，但"整个会话字面上恰好一次"在此路径未保证。根治需把会话级 Hooks 上移到顶层装配（方案 B）或给 `sessionStart` 加实例级幂等 |
| 2 | `Cli:1045`（runRepl 级一次）与 `Fullscreen:653`（每次用户输入一次）仍各自 `Hooks.load` | `onUserPromptSubmit` 功能照常，但重复加载未消除；要收敛需把 sessionHooks 贯穿全部装配链 |
| 3 | 每会话配置读取 = **2** 次（主 loop 1 + SubAgents 1），不是全局 1 次 | **子代理路径已 0 重复**（原为 N 次），这是"复用外层已加载实例"的字面实现，未做跨装配点合并 |
| 4 | `Hooks.setLoaderForTest` 是 static 全局接缝 | 当前靠"不开并行 + `@AfterEach` 复原"隔离；若将来 surefire 开并行，需给相关测试加 `@ResourceLock` |
| 5 | 红阶段两断言非 `assertAll`，`loadCount` 的红值未打印（第一个断言短路） | 绿阶段该断言执行并通过，约束有效 |

以上已登记为 `OPEN-ITEMS.md` **§2.13**，并同步 §2.7 状态为 `✅ 已修(第6批)`、§4 加收口记录。**要 100% 收敛需要单独一轮**（方案 B 级别的装配链改造），不塞进本批 —— 这与前 5 批"未验证方案不许落地"是同一条纪律。

---

## 5. 验证与自检

```
JAVA_HOME=D:/software/jdk-21.0.2 /c/tools/apache-maven-3.9.9/bin/mvn -B test
→ Tests run: 2570, Failures: 0, Errors: 0, Skipped: 4
→ BUILD SUCCESS · All coverage checks have been met
```

- 自检 gate：3 个生产文件（`SubAgents +12/−1`、`AgentLoop +70/−2`、`Hooks +36/−0`）+ 1 个新增测试；**测试删除行 0**。
- **换行符**：`Hooks.java` 工作区历史遗留 CRLF（511/511）而 HEAD 纯 LF，编辑前已二进制转回；最终 6 个文件工作区 CRLF 全 0，`Cli.java`/`Fullscreen.java` 的 LF 数与 HEAD 一致且 numstat 为空（确认未改）。无整文件重写。
- `git status` 仅 3 改 + 1 新增，HEAD 仍 `f0f6aa9`（提交前）。

---

## 6. 六批总账

| 批次 | 主题 | 测试 |
|---|---|---|
| 1 | 挂账核实 + 路径边界 | 2526 → 2544 |
| 2 | 并发与生命周期 | 2544 → 2558 |
| 3 | 协议数据面 + P0/P1 根治可行性 | 2558 → 2560 |
| 4 | 交互层与文档口径（收官） | 2560 |
| 5 | 挂账清零 + 纪律固化 | 2560 → 2568 |
| **6** | **§2.7 Hooks 外层注入专项** | **2568 → 2570** |

合计修 **26 项缺陷**、新增 **49 个测试**、4 次主动撤回/否决半成品修复。

**下一步**：§1 两条 P0/P1 根治（需 `pom.xml` 授权 / `CREATE_SUSPENDED` 决策 / `net/` 放开）、§2.1 `rawPost` 限流独立专项、§2.13 的会话级 Hooks 上移、§3 的 7 个待拍板决策。这些都属于"需要拍板或单独立项"，常规轮次已清完。
