# 变更集定向复审 · R519~R526(2026-10-18)

> **为什么做这一轮**:10-05 的 6 批分期 review 已覆盖全仓,不需第 7 批全量。
> 但 R519~R526 的改动横跨权限门 / 路径安全 / 进程树 / 构建链,各自有测试却**没做过集中一致性审查**——
> 单点正确不等于组合正确。本文件只审这个变更集。
>
> 范围:`c8a280b^..cadce20`,**41 文件 +1367 / -293**(仅 src/main)。
> 基线:`./mvnw -B verify` → 1097 / 0 失败 / 0 错误 / 2 跳过,覆盖率 78.10%(2026-10-18 实测)。

---

## 1. 复审方法

不做逐行重读(那是重跑一轮全量),而是**按"不变量"核对**:

1. 列出变更集新增的**安全机制**(`subtreeContainmentFilter` / `uniqueTempSibling` / `ProcessTree`) → 找出**应该覆盖的全部调用点** → 逐个核对是否真的挂上;
2. 对标"同一类入口"的防护是否**口径一致**(读路径 vs 删路径 vs 杀进程路径);
3. 对每个假设**先取证再下结论**(本轮有两次假设被代码证伪,见 §3)。

---

## 2. 三个机制的覆盖核对

| 机制 | 引入 | 应覆盖 | 实际覆盖 | 结论 |
|---|---|---|---|---|
| `ProcessTree.killTree` | R523 | 所有"杀进程树"入口 | `BashTool`(2 处:`:71` 超时/取消、`:94` 按 pid)、`StdioTransport:207` | ✅ **完整**。三处共用同一口径,宽限期由调用方自定(三种语义,不收是对的) |
| `uniqueTempSibling` | R523 | 所有"原子替换"入口 | `EditTool:269`、`WriteTool:88` | ✅ **完整** |
| 目录遍历越界防护 | R521/R490 | 所有 `Files.walk` / `walkFileTree` | 见 §2.1 | ⚠️ **读路径完整,删路径未覆盖** —— 见 §2.2 |

### 2.1 全量遍历点清单(11 个文件)

| 文件 | 方式 | 防护 | 起点 |
|---|---|---|---|
| `GlobTool` | `Files.walk` | `subtreeContainmentFilter` ✓ | cwd 内用户 path |
| `GrepTool` | `Files.walk` | 同上 ✓ | cwd 内用户 path |
| `RepoMapTool` | `walkFileTree` | `isInside` + `SKIP_SUBTREE` ✓ | cwd 内用户 path |
| `ReadTool` | `Files.list` | `walkFileTree+isInside` ✓ | cwd 内 |
| `SessionJanitor` | `Files.list`×3 | 只列一层 + TOCTOU 复校验(09-30 已核) ✓ | `~/.jcc` 自有目录 |
| `Session` | `Files.list`×2 | 只列一层 `.jsonl` | `~/.jcc` 自有目录 |
| `Skills` / `AgentRoles` | `Files.list` | 只列一层,不递归 | 配置目录 |
| **`BackgroundTasks:271`** | **`Files.walk`** | **无** | `~/.jcc/.../tasks` |
| **`Checkpoints:191,444`** | **`Files.walk`×2** | **无**(`resolveInside` 只护入口,不护 walk) | `~/.jcc/.../checkpoints` |

### 2.2 发现:删路径未挂 junction 防护(P3,纵深防御)

`BackgroundTasks.deleteRecursively` 与 `Checkpoints.deleteRecursively` 的实现相同:

```java
try (var stream = Files.walk(dir)) {
    stream.sorted(Comparator.reverseOrder()).forEach(p -> Files.delete(p));
}
```

`Files.walk` **默认不跟随符号链接,但 Windows junction 在 NOFOLLOW 语义下仍是目录、会被下钻**
(这正是 R521/notes/430 实测过的形态)。所以若 `dir` 内存在指向区外的 junction,
`sorted(reverseOrder())` 会**先删掉目标目录里的真实文件**,再删 junction 本身 —— 从"读越界"升级为"**删越界**"。

**为什么定 P3 而不是 P1**:两处的 `dir` 都来自**程序自有资产目录**(`JccPaths.projectAssetDir(cwd).resolve(...)`),
不是 cwd、也不是模型入参。恶意仓库没有写 `~/.jcc` 的权限,构造不了这个前提。
所以这是**纵深防御缺口**(假设资产目录被污染),不是当前可利用的漏洞。

**建议**(不急着改):若要做,只需在 `Files.walk` 后加与读路径同源的一道锚定 ——
但更根本的是 §2.3。

### 2.3 发现:同一安全不变量有两套实现(P2,结构性)

防 junction 越界现在有两个实现:

- **stream 版**:`PathSafety.subtreeContainmentFilter(cwd)` —— 用 filter,不能真剪枝,靠"父目录入集合 + 子孙传染";
- **walkFileTree 版**:`PathSafety.isInside(cwd, dir)` + `SKIP_SUBTREE` —— 真剪枝,更高效。

两者都正确,但**没有单一入口**。后果已经显现:§2.1 里有 4 处 walker 没挂防护(2 个读、2 个删),
而**逐处核对只能靠人工列举**——迟早会漏第三个。

**建议**:把"遍历目录时如何防越界"收敛成一个 API(例如 `PathSafety.containedWalk(cwd, root)`,
内部自带 stream 与 visitor 两种适配),让"忘了挂"变成"编译期就不存在这个分支"。
这是结构性改动,建议与 TUI 拆分一起立项,不夹在复审里做。

---

## 3. 两次被证伪的假设(记录,避免后人重复误报)

| 假设 | 实测 | 结论 |
|---|---|---|
| "RepoMapTool 是第三个没挂 junction 防护的 walker"(见 §2.1 它只有 `Files.walkFileTree`) | 读代码:`preVisitDirectory` 里已有 `!isInside → SKIP_SUBTREE`,`visitFile` 还跳 `isSymbolicLink` | **假设不成立**。它比 stream 版更彻底(真剪枝),不要当缺口报 |
| "`BackgroundTasks`/`Checkpoints` 的递归删除可被恶意仓库触发" | 追 `dir` 来源 = `~/.jcc` 程序自有资产目录,非 cwd、非模型入参 | **不可利用**,降为纵深防御(P3) |

**方法上的教训**:变更集复审最大的风险不是"没查到",而是"把不存在的问题写成结论"。
本轮两次都靠"先追调用点/追数据来源再下判断"拦住 —— 这一步不能省。

---

## 4. 结论

| 项 | 结论 |
|---|---|
| `ProcessTree` 口径统一 | ✅ 完整,三处无遗漏 |
| `uniqueTempSibling` | ✅ 完整,两处无遗漏 |
| 读路径越界防护 | ✅ 完整(4 个 walker 全覆盖) |
| 删路径越界防护 | ⚠️ 未覆盖,但作用域为自有资产目录 → **P3 纵深防御**,非可利用漏洞 |
| 防护实现收敛 | ⚠️ 两套实现并存 → **P2 结构性**,建议单独立项 |
| 变更集整体 | **无 P0/P1**。R519~R526 的修复质量高于变更集的平均水平(每处都有反向验证) |

**不需要第 7 批全量 review。** 下一步应转向:① 防护实现收敛(§2.3);② 删路径补锚定(§2.2,可并入 ①);③ TUI 可测性(见 TUI 专项)。

> **状态更新(2026-10-20)**:§2.2/§2.3 已落地,见 §8 与 [notes/437](notes/437-删路径锚定与walker收敛.md)。

---

## 5. TUI 专项("前端"提升评估)

### 5.1 先澄清:这个仓库没有 Web 前端

全仓 0 个 `package.json` / `*.html` / `*.vue` / `*.tsx` / vite 配置。所谓"前端"就是**终端 UI**,
即 `dev.jclaudecode.tui` 包:

| 文件 | 行数 | 职责 |
|---|---|---|
| `Fullscreen.java` | **1525** | 终端生命周期、输入循环、渲染装配、**命令分发**、权限询问、流式回调 |
| `Layout.java` | 560 | 纯函数式布局:UiState → 行 |
| `Keys.java` | 244 | 按键解析 |
| `UiState.java` | 170 | UI 状态(含 blocks 上限 200) |
| `Tui.java` | 144 | REPL 侧渲染助手 |
| `MarkdownHighlighter.java` | 142 | Markdown 高亮 |
| `Palette.java` | 105 | 主题 |
| **合计** | **2890** | |

### 5.2 现状:不是"没法测",是"接缝没被用起来"

本轮修正了一个常见误判:**`Fullscreen` 早就可测**——
`forTest(...)` 注入 jline dumb terminal(不碰真实 tty)、`stateForTest()` 暴露状态,
还有 `BranchNoticeIntegrationTest` 这类分支集成测试。TUI 已有 **20 个测试文件 / 1745 行**。

真实瓶颈是**两条**:

| 瓶颈 | 证据 |
|---|---|
| **命令分发是一整块 if 链** | `slashCommand` 占 **L584~L1002 = 419 行**,即 Fullscreen 的 **27%**;`SlashCommandParityTest`(88 行)只验命令名集合(28 主名 + `/quit` 别名)对齐,不验任何分支行为 |
| **渲染分支靠组合爆炸** | `Fullscreen` 指令覆盖 **24.8%**(missed 2396);四个匿名实现尤其低:`Approver` 10.5%、`ChatProvider.Listener` 18.8%、`ToolObserver` 11.5%、`PermRequest` **0%** |

### 5.3 提升顺序(按 ROI,不要倒着做)

| 步 | 做什么 | 为什么是这个顺序 | 风险 |
|---|---|---|---|
| **1** | **把 `slashCommand` 的 419 行拆成"命令表 + 独立 handler"**:每个 `if (cmd.equals("x"))` 的体抽成私有方法,登记进 `Map<String, Handler>`。**纯机械转换,零行为变化** | 拆完立刻能对每个 handler 单测(不需要驱动整个 loop),是把 24.8% 拉起来的最短路径 | 低。可用"命令名集合不变 + SlashCommandParityTest 仍 28+1 对齐"作为过程断言 |
| **2** | **给渲染分支补参数化矩阵测试**:复用已有的 `forTest` + dumb terminal,给定 (UiState, width, height, palette) 断言输出行 | `Layout` 已有 332 行 LayoutTest 的先例,这套范式可以平移到 Fullscreen 的状态行/提示区/权限面板 | 低 |
| **3** | **与 `Cli.run()` 的 28 条主命令判定(源码 42 处 `equals`)合并为共享命令表** | 这是台账定性"单独立项"的结构性重构;放在 1 之后,因为 1 已把 TUI 侧整理成可机械合并的形态 | 中 |
| **4** | 新特性(主题/布局/滚动等) | **最后**。在 24.8% 覆盖上叠特性 = 放大回归面 | — |

### 5.4 我的判断

**能提升,但提升点是"可测性与结构",不是"更好看"。**

- 现在的 TUI 功能是完整的(全屏、steering、权限面板、主题、命令面 28 主名 + 1 别名),缺的不是特性;
- 真正的债是**419 行 if 链**和**24.8% 覆盖**——前者让每个命令分支都无法独立验证,后者让渲染回归只能靠手点;
- 第 1 步是**纯机械拆分**,可以一次做完且不改变任何行为,做完覆盖率会立刻抬升。这是投入产出比最高的一步,也是后续所有工作的前提。

**不建议**在没有第 1 步的情况下直接做第 4 步(加特性)——那会让 1525 行的类继续膨胀,而回归验证仍然为零。

---

## 6. 后续动作:TUI 第 1 步已落地(同日)

§5.3 的第 1 步("419 行 if 链 → 命令表 + 独立 handler")已完成,详见
[notes/434](notes/434-TUI命令表拆分.md)。

| 项 | 结果 |
|---|---|
| `slashCommand` | 419 行 → **21 行**(遍历表 + 兜底) |
| 分支 | 28 个 if → **28 个 `hXxx(String)` 方法** + 28 个表项 |
| 类总量 | 1525 → 1701 行(+176,方法签名/表项/Javadoc 的结构开销) |
| 行为 | **零变化**:分支体逐字搬迁、匹配条件逐字复制、表项顺序 = 原 if 链顺序 |
| 验证 | 1097 / 0 失败 / 0 错误 / 2 跳过;`SlashCommandParityTest` 28 主名 + 1 别名仍对齐;覆盖率 **78.10% → 78.21%** |

**未做**(有意):没有加"表结构不变量"单测 —— 构造 `Fullscreen` 需要 provider/registry/gate/session
整套依赖,而 `SlashCommandParityTest` 已守住命令名集合。等第 3 步把表抽成可独立构造的值对象时再加,
现在加等于"为测试而放宽封装"。

**下一步**:第 2 步(渲染分支参数化矩阵测试)/ 第 3 步(与 `Cli.run()` 合并共享命令表,单独立项)。

### 6.1 第 2、3 步也已落地(同日)

详见 [notes/435](notes/435-TUI第2-3步分支覆盖与命令清单收敛.md)。

| 步 | 做了什么 | 结果 |
|---|---|---|
| **第 2 步** | `BranchNoticeIntegrationTest` 从 3 个分支扩到 **18 个**(新增 15 个,6 例):含 R517 修的 4 个"loop 为 null 降级"分支、`/rewind` 三种参数校验、`/export`、未知命令兜底、`/exit` | 该测试类 4 → **10 例**。`/models` `/goal` `/doctor net` 刻意排除(起线程/出网会 flaky),边界已写进注释 |
| **第 3 步** | 新增 `dev.jclaudecode.cli.SlashCommands` 作**测试期规格**;`SlashCommandParityTest` 从"两侧字面量互比"升级为"实现 vs 规格" | 新增命令忘加规格、或加了规格漏实现,都会红;别名归属也有显式断言 |

**第 3 步刻意没做的**:
- 不加 `summary` / `mutating` 字段 —— 当前无消费者,加了是死字段;
- 不碰执行逻辑(REPL `PrintStream` vs TUI `state.notice` 的输出槽抽象) —— 属独立重构;
- `Cli.run()` 的 28 条主命令判定(源码 42 处 `equals` 出现)**没有**改成表驱动 —— 那里混着参数解析与副作用,机械搬迁收益不如 TUI 侧,等输出槽抽象立项时一起做。

**验证**:全量 **1103 / 0 / 0 / 2**,BUILD SUCCESS;BUNDLE 覆盖率 **78.21% → 79.20%**(+0.99pp)。

---

## 7. R527 定向复审与修复(2026-10-20)

对 `cadce20..HEAD`(R527 第 1/2/3 步)做一次定向复审:**无 P0/P1**,逐分支核对后
“零行为变化”成立。发现 1 项 P2 与 5 项 P3,已全部修复:

| 级别 | 问题 | 修复 |
|---|---|---|
| P2 | `BranchNoticeIntegrationTest` 的 `/tasks` `/effort` `/mode` `/plan` 只断言 `notice` 非空;未命中时会落到未知命令兜底(同样非空),断言可能空转 | 改为断言各分支特有文案:`暂无后台任务` / `推理强度:` / `当前权限模式:` / `[plan 模式` |
| P3 | `/exit` 测试只验证 `input` 被清空;而 `submit()` 对任何斜杠输入都会清空 input,唯一副作用 `running=false` 无断言;`/quit` 别名也无行为验证 | `Fullscreen` 增加包私有 `runningForTest()`;同一用例验证 `/exit` 与 `/quit` 都置 false 且不写兜底 notice |
| P3 | `SlashCommands` 的 Javadoc 称“单一来源”,实际仅测试引用;`names()` 声称不可变却返回可变集合;`aliases` 声明可空却直接 `addAll`;`isKnown()` 无调用方 | 改为“测试期规格”并写清校验边界;`names()` / `allNames()` 返回 `Set.copyOf`;`Entry` 紧凑构造器做 null 规整与防御性复制;删除死 API |
| P3 | `SlashCommandParityTest` 的 `assertTrue(spec.containsAll(primary))` 恒真;别名归属未校验 | 删除恒真断言;增加主名唯一性与 `/exit -> /quit` 别名归属断言 |
| P3 | `Fullscreen` Javadoc 的 `@link` 指向 `src/test` 中不存在的包路径 | 改为 `{@code SlashCommandParityTest}`(主源码不硬链测试类) |
| P3 | 文档计数口径:把源码 `equals` 出现次数 42 当成命令数;分支数写成 3→15 / 新增 12 | 统一为“28 主名 + 1 别名”“3→18(新增 15)”;根因与过程见 notes/436 |

### 7.1 验证

| 项 | 结果 |
|---|---|
| 定向测试 | `BranchNoticeIntegrationTest` **10** 例 + `SlashCommandParityTest` **2** 例,0 失败 |
| 全量 | `./mvnw -B -o verify` → **1103** / 0 失败 / 0 错误 / 2 跳过,BUILD SUCCESS |
| 覆盖率 | BUNDLE **79.22%**(35625/44968 指令;本轮 +0.02pp) |
| 计数复核 | `Cli.java`:`equals("/x")` 42 处、去重 **28**;`Fullscreen.java`:71 处、去重 **29**(28 + `/quit`) |

---

## 8. 批次 2:删路径锚定与 walker 收敛(2026-10-20)

承接 §2.2/§2.3。无 P0/P1;两项结构性遗留均已落地:

| 项 | 改法 | 验证 |
|---|---|---|
| 删路径越界 | `PathSafety.deleteRecursively(containmentRoot, dir)`:`walkFileTree` + `isInside`;越界子目录 `SKIP_SUBTREE` 并只删链接;目标自身越界抛 `IOException` | Windows junction 正反向用例:区外文件保留、任务目录删净 |
| 实现收敛 | 新增 `PathSafety.containedWalk(cwd, start)`;Glob/Grep 改走统一入口;BackgroundTasks/Checkpoints 的 4 处删除改走统一入口 | 原有工具测试 22 例全过 |
| 文档 | notes/437;notes/436 §5 标记已落地 | — |

**验证**:`./mvnw -B -o verify` → **1107** / 0 失败 / 0 错误 / 3 跳过,BUILD SUCCESS;
覆盖率 **79.30%**(35677/44992 指令,较上轮 +0.08pp)。

**实测教训**:仅靠 `postVisitDirectory` 删除被跳过的 junction 会残留链接,导致父目录非空;
改为在 `preVisitDirectory` 判定越界时先删链接本身。详见 notes/437 §2.3。

---

## 9. 批次 3:渲染参数化矩阵(2026-10-20)

§5.3 第 2 步落地。新增 `LayoutMatrixTest`,复用 `Layout.compose` 纯函数,不启动终端。

| 项 | 结果 |
|---|---|
| 矩阵 | 8 状态 × 5 高度 × 4 宽度 × 2 ANSI × 2 主题 = **640** 组;两个参数化用例 + 6 个定向用例 = **1286** 个测试调用 |
| 断言 | 行数恒等于 height、每行宽度恒等于 width、主题只改颜色、状态栏保留行、权限提示优先于斜杠提示、notice 抑制输入、面板行数上限、滚到底可见最后正文 |
| 新缺陷 | **0**(本轮只补测试,未改生产代码) |
| 验证 | 全量 **2393** / 0 失败 / 0 错误 / 3 跳过,BUILD SUCCESS;覆盖率 **79.31%**(+0.01pp) |

详见 [notes/438](notes/438-TUI渲染参数化矩阵.md)。

**结构性重构(仍未做)**:§5.3 第 3 步 —— 输出槽抽象(REPL `PrintStream` vs
TUI `state.notice`)+ `Cli.run()` 与命令表合并。该批会改生产分发逻辑,需单独成批、单独验证;
本页 §10 的“批次 4”是复审 + P1/P2 修复,不等同于这次重构。

---

## 10. 批次 4:命令分发复审与 P1 修复(2026-10-20)

对 `Cli.runRepl` 的斜杠命令分发、`Fullscreen.slashCommands()`/handler、`SlashCommands`
规格与输出槽做定向复审。**无 P0;2 项 P1、7 项 P2**。

### 10.1 已修复

| 级别 | 问题 | 修复 |
|---|---|---|
| P1 | TUI `/restore <编号>` 首个任务前 `loop == null` → NPE 逃出 handle → 回退区块模式 | 前置 loop 守卫,统一中文降级 |
| P1 | TUI `/goal <条件>` 新开目标时 `active()==false`,落入同步 `runLoop`,界面冻结、ESC 失效 | 改为“只有真正会跑 runLoop 的输入才后台化” |
| P2 | REPL 未命中的 `/xxx` 直接发给模型;TUI `/tasks xyz` 报“未知命令”;REPL 不认 `/quit` | REPL 加未知斜杠兜底;`/tasks` matcher 改 `startsWith("/tasks ")`;REPL 接受 `/quit` |
| P2 | TUI `/trust-hooks confirm`、`/trust-mcp confirm` 在看不到原文时允许盲授权 | TUI 拒绝 confirm,提示到 REPL 查看原文后授权 |
| P2 | TUI `/diff <路径>` 静默忽略参数 | 明确提示“仅支持会话总览,单文件请到 REPL” |
| P2 | TUI `/compact` 首个任务前 NPE,异常类名暴露给用户 | 前置 loop 守卫,统一中文降级 |

### 10.2 验证

| 项 | 结果 |
|---|---|
| 定向 | `BranchNoticeIntegrationTest` **16** + `CliReplTest` **10** + `SlashCommandParityTest` **2**,全过 |
| 全量 | `./mvnw -B -o verify` → **2400** / 0 失败 / 0 错误 / 3 跳过,BUILD SUCCESS |
| 覆盖率 | BUNDLE **80.04%**(36084/45080 指令;较上轮 79.31% **+0.73pp**) |

详见 [notes/439](notes/439-命令分发复审与P1修复.md)。

### 10.3 第 5 批收尾(2026-10-20)

- **P2-1 steer**:busy 时输入编辑不再早退;普通文本进 `loop.steer`;busy 斜杠命令明确拒绝
  并提示先 ESC;`/goal` 首任务前把 goal loop 发布到字段,steer 可用。
- **P2-2 模型切换**:TUI `/model` 同步更新 `provider`、写 session meta、重绑 TaskTool,
  子代理不再持旧模型。
- **P2-3 `/help`**:改消息区多行区块,命令名由 `SlashCommands.ALL` 生成;`HelpNoticeTest`
  由 `HelpTextTest` 取代,断言规格内全部名字。
- **P3-1~P3-9**:restore 计数、cleanup 提示、sessions 首条 id、状态栏统计、REPL model 提示、
  TUI theme 失败提示、REPL 历史污染、resume `/plan` 均已处理。
- **额外**:TUI 自定义命令此前被未知命令兜底拦截;现在先查 `Skills.expandCommand`,
  命中则交回 submit 展开,并有回归用例。

详见 [notes/440](notes/440-命令分发收尾与P2-P3闭环.md)。

### 10.4 验证

| 项 | 结果 |
|---|---|
| 定向 | `BranchNoticeIntegrationTest` **20** + `CliReplTest` **10** + `SlashCommandParityTest` **2** + `HelpTextTest` **3**,全过 |
| 全量 | `./mvnw -B -o verify` → **2403** / 0 失败 / 0 错误 / 3 跳过,BUILD SUCCESS |
| 覆盖率 | BUNDLE **79.96%**(36192/45261 指令;较第 4 批 80.04% 略降,因新增分支/文案) |

**剩余唯一事项**:输出槽抽象 + `Cli.runRepl`/TUI 命令表合并(§5.3 第 3 步)。
这是独立的结构性重构,不再有已知的功能性 review 缺陷。

---

## 11. 批次 6:R531~R532 收尾 + live 文档一致性(2026-10-23)

对 `cadce20..HEAD`(R527~R532)做定向复审,并单独核对 HEAD `013b730`(软著材料包 +
README 权限示例)。**无 P0/P1;4 项 P3**(3 代码 / 1 注释)+ 一批 live 文档漂移。

### 11.1 结论

| 项 | 结论 |
|---|---|
| README/README.en 权限示例 | ✅ 与 `SettingsManager` 的 `permissions.allow/deny` 一致(HEAD 修正正确) |
| 软著 `01/02/03/05` 行数口径 | ✅ 不矛盾:总行数 26,727(`wc -l`)、去空行 25,083 + 107 条分隔注释;测试调用数 2,393 为 10-20 快照 |
| `PathSafety.containedWalk` / `deleteRecursively` | ✅ 4 个 walker + 4 处删除全部挂同一锚定口径;`PathSafetyDeleteTest` 覆盖区内 junction / 目标即 junction / POSIX 软链 |
| TUI goal 状态文案 | ⚠️ PAUSED/BLOCKED 时文案仍写“插话”,实际起普通对话 → 已改并补回归 |
| TUI `/model` 与活跃 goal | ⚠️ 静默丢弃 goal,`GoalTool` 仍注册、状态栏残留 → 已清理并提示 |
| `SlashCommands` Javadoc | ⚠️ “未被生产代码引用”已不成立(`/help` 文本消费) → 已改 |
| live 文档计数/路径 | ⚠️ README/EN/srs/ARCHITECTURE/USAGE 多处停留在 1097 测试、413 笔记、`.jcc/settings.json` → 已同步 |

### 11.2 验证

| 项 | 结果 |
|---|---|
| 定向 | `BranchNoticeIntegrationTest` **21** + `SlashCommandParityTest` 2 + `HelpTextTest` 3,全过 |
| 全量 | `./mvnw -B -o verify` → **2404** / 0 失败 / 0 错误 / 3 跳过,BUILD SUCCESS |
| 覆盖率 | BUNDLE **79.96%**(36192/45263 指令) |

详见 [notes/441](notes/441-R532复审收尾-goal状态与文档计数.md)。

**方法提醒**:Grep 结果里的代码摘录会裁剪行首缩进,格式结论必须回读原文;
本轮差点据此把 4 处正常缩进误报为缺陷。



