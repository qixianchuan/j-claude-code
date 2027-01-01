# 404 — 对标 soloncode-ref 第二轮吸收批(R494 / R495)

> 轮次说明:接手方已占用 R493(notes/403),故本轮为 **R494/R495**;笔记号让位到 **404**。
> 输入:`C:\Users\<user>\Desktop\code\soloncode-ref`(**v2026.9.12**,比第一轮对标时的 v2026.9.8 更新)
> 方法:三路并行侦察(CLI 能力面 / SDK 与扩展点 / 设计文档与变更史)→ 逐条对照本项目现状 → 只吸收
> **不破坏"零依赖 + 可 GraalVM 原生编译"两条约束**的部分。第一轮规划的 G1~G10 见
> `docs/plan-soloncode-对标迭代.md`(2026-09-10,当时 v0.4 / 452 测试)。

---

## 1. 一句话结论

SolonCode 的优势仍在**生态与多端**(CLI/Web/Desktop/IM + SDK + UI 扩展),而这些大多依赖
Solon AI 框架与 Reactor,**对本项目不适用**(见 §4);真正值得抄的是它在
**"垃圾怎么清、扩展点怎么定字段"**这两类**工程判断**上的取舍 —— 本轮吸收两项(R493/R494)。

---

## 2. 能力对照(只列有决策价值的)

| 能力 | SolonCode 现状 | 本项目 | 本轮处置 |
|---|---|---|---|
| 数据目录垃圾清理 | `SessionJanitor`:只清"僵尸"(无转写/无队列/meta 空),**10 分钟新鲜度保护**,删除失败静默待重试 | **无**(实测 `~/.jcc/projects` 已积 12861 个目录、7228 个空壳) | ✅ **R493 吸收** |
| agents frontmatter 字段 | `name`/`description`/`tools`/`model`/`enabled`/`hidden`/`disallowedTools` | `name`/`description`/`tools` | ✅ **R494 吸收 `hidden`+`disallowedTools`**;`enabled`/`model` 见 §5 |
| 扩展点目录约定 | `skills/` `agents/` `commands/` `memory/` `AGENTS.md` 五套 | skills/agents/commands/memory/约定文件 **五套俱全** | ➖ 已对齐,无需动作 |
| 子代理 | `task` / `multitask` 并行,事件带 `parentRunId`/`taskId` 分组 | `task` 单任务 + 并行批 + 事件前缀 `[task:名]` | ➖ 我们的并行批在 AgentLoop 内,粒度不同但能力等价 |
| 插话(steer) | 稳定 ID + `runId` 隔离 + 邮箱原子操作(修过"错投/重复执行") | `drainSteersAsQueued`,随下轮请求发出 | ⏸ 未吸收(见 §5) |
| rewind | 按 `runId` 找锚点走 API 删;**禁止直接改 ndjson**(缓存会复活) | `/rewind` 按用户输入轮数回退 | ➖ 语义一致,口径不同(我们以"用户输入轮"为单位,更贴近直觉) |
| 契约版本与降级 | 每个 UI 块带 `schemaVersion` + 强制补 `fallback.text` | 转写为 JSONL 无版本字段 | ⏸ 未吸收(见 §5) |
| 有界背压 | 不无界预取,缓冲上限 1000,超限报错 | MCP push 队列已用有界 `ArrayBlockingQueue` | ➖ 已对齐 |
| 工具数量取舍 | **移除 `ApplyPatchTool`/`LuceneSkill`**,理由:减少工具上下文 | 内置工具 14 → 15(加 WebSearch) | ⏸ 反向判断:我们在扩、它在减 —— 值得警惕(见 §5) |

---

## 3. 本轮吸收:两项

### R494 会话目录垃圾清理(`/cleanup` + 数据根隔离)

**问题不是"没想到清",而是"清的对象与垃圾长得一样"**:每个 cwd 对应 `projects` 下一个目录,
而会话是**先建目录后写转写** —— "开过没写"的目录和垃圾完全同形。
实测:`12861 个目录 / 7228 个空壳 / 其中 1 个只含 `.jsonl.tmp` 崩溃残留`。

学它的三条纪律(逐条照抄,理由也一并抄):

1. **只删"可证明是垃圾"的** —— 目录内除 `*.tmp` 外没有任何条目。
   **认不出来的条目一律保留**,尤其**软删回收站**(`<id>.jsonl.deleted-<ts>`,
   `/sessions rm` 留给用户的恢复手段)只要出现就整目录放过。
2. **新鲜度保护 10 分钟** —— "已 open 但还没写第一条转写"的活会话在窗口内与目标完全同形,
   **只有时间能区分**。
3. **失败不致命** —— 删不掉就记数跳过,不中断整批、不抛异常(维护动作不该让主流程失败)。

**加了一条它没明说但必须有的**:删除前**重新校验**。
清单可能是几秒前扫出来的,期间目录刚被写进真实会话 —— 不重新校验就会照单删掉活数据。
这条单独写了用例(`purgeSkipsDirThatGainedContentAfterScan`),变异验证确认它真的在守。

**根因与清理同样重要**:测试以 `@TempDir` 为 cwd → 每个临时路径哈希出一个项目目录 →
写进**真实** `~/.jcc`。查清后修法是两处小改:

- `JccPaths.home()` 增加系统属性 `jcc.home`(优先级:属性 > `JCC_HOME` > `user.home`);
- `pom.xml` 的 surefire 加一行 `<jcc.home>${project.build.directory}/test-home</jcc.home>`。

**一次配置覆盖全量测试,零测试文件改动**。实证:跑全量前后 `~/.jcc/projects` 目录数
**12861 → 12861(不变)**,污染转移到 `target/test-home`(39 个,`mvn clean` 即清)。
并补了不变量测试 `TestDataRootIsolationTest` —— 这类污染不会让任何测试变红,
只能靠"明确断言不许落到真实家目录"来守。

### R495 agents frontmatter 补两个字段

- **`disallowedTools`** —— 与已有的 `tools` 白名单**正交**:白名单是"只要这几个",
  黑名单是"除了这几个"。**冲突时黑名单优先**(收敛到更窄的一侧),同样只能收窄不能扩权。
- **`hidden`** —— 不在系统提示词的"可用子代理角色"清单里出现,**但仍可派发**。
  它解决的是"角色多了清单本身占上下文",不是停用(停用改扩展名即可,那是文件层的事)。
  顺带修了一处:`hasCustom` 只统计可见角色,否则全是 hidden 时会注入一个**只有表头的空清单**。

测试特意**直接钉住注册结果**(给 `SubAgents.registerIfAllowed` 开包可见接缝)而不是只测解析 ——
只测 `parse` 的用例在"删掉黑名单分支"时**照样绿**,那是典型的"算出来没被消费"。

---

## 4. 因约束而不适用(明确排除,不是遗漏)

| 它的做法 | 为什么不用 |
|---|---|
| Reactor 响应式 `Transport`(`Flux`/`Mono`/`Sinks`) | 需引入 Reactor,违背零依赖 |
| Solon IoC 容器做扩展注册(`Solon.context().subBeansOfType(...)`) | 需引入框架;我们的扩展点用**文件约定**(skills/agents/commands)已足够 |
| `META-INF/solon/*.properties` 私有 SPI | 非 JDK SPI(`META-INF/services`),换框架即失效 |
| 注解式工具暴露(`@ToolMapping` + 反射) | 需框架;我们的工具是显式注册,启动成本与 native 兼容都更好 |
| Lombok / snack4 / slf4j | 零依赖红线 |
| Web/Desktop/IM 多端 | 违背"终端优先"定位(第一轮已判定 G10 远期) |

---

## 5. 未吸收项与触发条件(诚实记账,不是漏做)

| 项 | 为什么不现在做 | 什么条件下重评 |
|---|---|---|
| agents 的 `enabled: false` | **已有等价机制**:扩展名不是 `.md` 就不被扫描(改名为 `.md.off` 即停用),再加一个字段是冗余开关 | 若用户反馈"想在一个文件里成批停用/恢复" |
| agents 的 `model`(每角色不同模型) | 需要"按角色构造另一个 provider",牵动 provider 工厂与密钥/端点的装配链;收益是子代理用便宜模型省钱 | 需要控制子代理成本时(与 `/effort` 一起设计) |
| steer 的 `runId` 隔离 + 邮箱原子操作 | 我们的 steer 是"下一轮请求前合并",没有它那种"运行期并发投递"的窗口,故无对应竞态可修 | 若把 steer 改成"运行中即时注入" |
| JSONL 转写的 `schemaVersion` + 降级 | 现在加没有消费方(没有旧客户端要兼容);契约版本号的价值在"有第二个读者"时才兑现 | 出现第二个读转写的组件(导出工具/Web 端)时 |
| **工具数量该减而不是加** | 它移除 `ApplyPatchTool`/`LuceneSkill` 是为省上下文;我们刚加到 15 个 | 每次新增工具前先问:这个工具的调用频率撑得起它常驻的上下文成本吗 |

---

## 6. 验证

- `mvn -o test`:**887 例 0 失败**(基线 866,+21 零删减,2 skipped);`mvn -o package` BUILD SUCCESS
- 新增:`SessionJanitorTest` 11 / `TestDataRootIsolationTest` 1 / `AgentRoleFieldsTest` 9
- **变异验证 5 处全中**:
  - 不区分条目类型 → 5 条红(含"软删回收站必须保留")
  - 去掉删除前重新校验 → `purgeSkipsDirThatGainedContentAfterScan` 红(TOCTOU)
  - 新鲜度保护失效 → `freshDirIsProtectedThenBecomesZombieAfterWindow` 红
  - 注册时不看黑名单 → 3 条红
  - 清单段不过滤 hidden → 2 条红
- **根因修复实证**:全量测试前后真实 `~/.jcc/projects` 目录数 **12861 → 12861**
- 真实数据只读报告:`12861 扫描 / 5633 保留 / 0 新鲜度保护 / **7228 可清理** / 耗时 1252ms`
  (5633+7228=12861,与实测文件数交叉吻合;含 `.jsonl.tmp` 的那 1 个目录被正确归入可清理)
