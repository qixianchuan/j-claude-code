# jClaudeCode 迭代计划 · 阶段三 R393~R412（2026-09-10）

> 承接：`docs/plan-soloncode-对标迭代.md` 的对标规划（G1~G10，轮1~12 已全部闭环，
> 见 notes/321~332；G7 LSP、G10 多端交付为规划内明确暂缓项）。
> 本计划是**对标学习的第二阶段**：继续从 `soloncode-ref` 取材，但转向"底座与工程水位"——
> 前 12 轮解决的是"能力有没有"，这 20 轮解决"能不能在真实环境里可靠地用"。

## 1. 现状快照（依据：git HEAD 261d482 + README + SRS v0.47 + 源码实测核对）

- **进度**：round 392 · notes 至 332（312 份）· **514 测试全绿** · SRS v0.47 · 已推送
- **对标台账**：G1~G6、G8、G9 已闭环；**G7（LSP）、G10（多端交付）维持暂缓**
- **已落地的对标记忆点**：steer 插话、/rewind、task 子代理（串行+并行+自定义角色）、
  Skills/自定义命令、memory 长期记忆、/models 模型发现、/goal 持续执行、--serve 无头 HTTP SSE
- **外部 review 基线声明**：`code-review-report-2026-09-10.md` 是基于 origin/master 的 **R338**
  写的（当时本地 11 个提交未推送），其中 **P0 裸 CR 注入经实测已闭环**（`\r` 已在
  `PermissionGate` 的 DANGEROUS_TOKENS 与 COMMAND_CONNECTOR 内）。
  → 该报告的 P1/P2 **不可直接当作待办**，本计划每条都先过"现状核对"闸门。

## 2. 新缺口清单（G11~G23，均经源码核对确认当前缺失）

判定口径：**纯 Java 可自研 + 不引入第三方运行时依赖 + 与纯终端形态兼容 + 不破坏 native 编译**。

| 编号 | 能力 | soloncode-ref 参照 | 价值 | 成本 | 现状核对结论 |
|---|---|---|---|---|---|
| **G11** | 无头协议对齐 + `--continue` 续跑最近会话 | `PrintMode.java:84`、`ContinueCommand`、`docs/run-headless-mode.md` | **高**（CI/脚本集成面） | 低-中 | `-p` 仅单次 JSON；无 `--continue`、无 stream-json 事件流 |
| **G12** | HTTP 代理支持 | `ProxyConfig` + `GeneralGroupDo.proxy*` | **高**（企业内网刚需，无代理即不可用） | 低 | 全工程 0 处 proxy 配置；JDK HttpClient 原生支持 ProxySelector |
| **G13** | 请求/SSE 空闲超时可配 + stdio 超时 | `GeneralGroupDo.*Retries`、`UPDATE_LOG 4.22 internalStream` | **高**（当前只设 `.timeout(10min)` 到响应头，流体内挂起无解） | 中 | 实测：Anthropic/OpenAI 仅 10 分钟整体超时，**无空闲超时**；MCP stdio `readLine()` 无超时 |
| **G14** | 新模型方言兼容（o 系列 / gpt-5） | `ModelsAdapterManager`、`ReasoningSupportUtil.java:57` | **高**（`max_tokens` 对新模型直接 400） | 中 | 实测：两个 Provider 都无条件 `body.put("max_tokens", ...)`；无 reasoning 字段 |
| **G15** | 用量/成本统计 + 预算熔断 | `PrintMode.estimateCostUsd:959`、`RunEndEvent.metrics` | 中高（防烧钱，长任务可观测） | 中 | 仅 `/model` 显示上下文百分比；无累计用量、无预算上限 |
| **G16** | 结构化输出 `--json-schema` | `PrintMode` 旗标 | 中（CI 机器消费） | 中 | 无 |
| **G17** | 权限模式扩展：`acceptEdits` + 沙盒模式 | `CliShell.handleHITL:454`、`GeneralGroupDo.sandboxMode` | 中（降低交互摩擦；沙盒约束写/执行在工作区内） | 中 | 现有三态裁决 + plan + bypass；无"本会话自动接受编辑"、无全局沙盒 |
| **G18** | Shell Tab 补全（/命令、工具名、模型、路径） | `CliCompleter.java:38` | 中（体验） | 中-高 | 无任何 Completer；jline-terminal 已在依赖（仅用于 raw 终端） |
| **G19** | 外部文件变更监听提示 | `portal/FileWatchService.java` | 低-中 | 中 | 无（JDK WatchService 可零依赖实现） |
| **G20** | 技能市场安装壳 | `market/MarketManager.java:18` | 中（生态入口） | 中 | 无；需联网 + 外部源可用性风险 |
| **G21** | 会话快照 / 过程重放 | `LastTraceService` + `ReActTrace` | 中（复盘与审计） | 中 | 无（有 JSONL 全量，但无结构化 trace 视图） |
| **G22** | 项目代码扫描缓存（`code.md` 三级扫描） | `UPDATE_LOG 8.26/8.24` | 低-中 | 中 | **与既有 RepoMap 高度重叠**，须先核对是否真缺口 |
| **G23** | MCP server→client request（sampling/roots） | ADR-013 已记录边界 | 低-中 | 高 | 边界已记录，解除条件未成熟 |

### 质量收口轨（并入同一节奏，非独立排期）

外部 review 的 P1/P2 条目**逐条先核对现状**，命中则就地闭环，未命中（已修）则降级记录轮。
已确认值得排的：**SSE 空闲超时**（并入 G13）、**max_tokens 新模型**（并入 G14）、
**孤儿 tool_use 致会话永久 400**、**Bash 双层截断口径冲突**、**ReadTool 1M 上限后置导致 OOM**、
**错误路径响应体未关闭**、**Delete 键误退出应用**、**native 冒烟（本机缺 native-image 构建器）**。

## 3. 循环纪律（沿用，不新增）

```
学习(读 soloncode-ref 源码，产出 notes/N) → 实现(决策回指 notes)
→ 验证(mvn test 全绿 + 守护测试) → git commit + 工程记录回写
```

- notes 从 **333** 顺延；commit message 带 `(round NNN) per notes/NNN`
- **动手前先核实现状**（plan §4）：已实现即降级为核对轮并记录，不硬造工作
- 每 4~5 轮一次"回归 + 三处一致性同步"（README 状态行 / SRS 头 / 工程记录节奏表与"当前位置"行；
  笔记份数必须实测 `ls docs/notes/*.md | wc -l`，不得由最大编号推算）
- 每 6~8 轮一次盘点轮，G 编号顺延
- **新能力轮必须当轮同步帮助文本**（notes/331 教训：欠账过 9 轮）
- 任何新能力不得引入第三方运行时依赖、不得破坏 native 编译

## 4. 轮次计划（R393~R412，共 20 轮）

### 段一 · 协议与网络底座（G11 ~ G13）

| 轮 | 类型 | 主题 | 内容与验收 |
|---|---|---|---|
| R393 | 学习 | 无头模式协议对齐（notes/333） | 学 `PrintMode.java:84` + `run-headless-mode.md`；定本仓 stream-json 事件序与退出码映射（对齐既有 --serve 结论语义，不另起炉灶） |
| R394 | 实现 | `--continue` + stream-json 输出（notes/334） | 续跑最近会话（省略 --resume id）；`-p` 增 `--output-format stream-json`；守护测试覆盖事件序与退出码 |
| R395 | 实现 | HTTP 代理支持（notes/335） | `JCC_HTTP_PROXY/HTTPS_PROXY` + `JCC_NO_PROXY`；作用于 LLM 与 MCP HTTP 两条链路；回环地址豁免；测试注入 ProxySelector |
| R396 | 一致性 | 回归 + 三处同步（notes/336） | 实测笔记份数；状态行轮次/用例数 |
| R397 | 学习 | 超时体系设计（notes/337） | 区分连接/响应头/流空闲三类超时；stdio 读超时与 TUI busy 逃生口（双击 Ctrl+C）一并设计 |
| R398 | 实现 | 超时可配 + stdio 超时（notes/338） | `JCC_API_TIMEOUT_*` 三档 + SSE 空闲超时 + stdio 读超时；补"代理挂起"仿真测试 |
| R399 | 一致性 | 回归 + 三处同步（notes/339） | 同 R396 |

### 段二 · 模型方言与成本（G14 ~ G16）

| 轮 | 类型 | 主题 | 内容与验收 |
|---|---|---|---|
| R400 | 学习 | 模型方言适配（notes/340） | 学 `ModelsAdapterManager` / `ReasoningSupportUtil`；定"方言能力表"最小形态（哪些模型禁 max_tokens、用 max_completion_tokens、支持 reasoning_effort） |
| R401 | 实现 | 新模型兼容（notes/341） | 按方言决定传 `max_tokens` 还是 `max_completion_tokens`；可选 `reasoning_effort`；o 系列/gpt-5 不再 400 |
| R402 | 学习 | 用量与预算（notes/342） | 学 `estimateCostUsd` 与 metrics 累计口径；定本仓 token 累计与成本表来源（不硬编码价目，走可配置） |
| R403 | 实现 | `/usage` + 预算熔断（notes/343） | 会话累计用量与估算成本；`JCC_MAX_BUDGET_USD` 超限即停并明确退出码 |
| R404 | 盘点 | 第二波盘点（notes/344） | 扫 R393~R403 新增面，分配 G 编号 |
| R405 | 闭环 | 视盘点结果（notes/345） | 闭环或记录性收口 |

### 段三 · 交互、权限与质量收口（G17、G18 + 质量轨）

| 轮 | 类型 | 主题 | 内容与验收 |
|---|---|---|---|
| R406 | 学习 | 权限模式扩展（notes/346） | 学 `handleHITL` 与 `sandboxMode`；定 `acceptEdits` 与沙盒在本仓的语义（与现有三态裁决、plan、bypass 的关系） |
| R407 | 实现 | acceptEdits + 沙盒（notes/347） | `/mode acceptEdits`；沙盒模式把写/执行约束在工作区内；守护测试锁"沙盒外一律拒绝" |
| R408 | 学习 | Tab 补全可行性（notes/348） | 评估 jline-reader（历史上 R356 决策为不引入）是否因补全面变化；非 tty 降级路径 |
| R409 | 实现/决策 | 补全落地或记录决策（notes/349） | 落地则补 /命令、工具名、模型名补全；不落地则按 R356 先例记录决策（"不引入"亦为合法决策） |
| R410 | 质量 | 质量收口波（notes/350） | 逐条核对外部 review 的 P1/P2（孤儿 tool_use、Bash 截断、ReadTool OOM、错误路径连接泄漏、Delete 键退出）；命中即闭环，未命中记录 |

### 段四 · 收官

| 轮 | 类型 | 主题 | 内容与验收 |
|---|---|---|---|
| R411 | 审计 | 二十轮收官审计（notes/351） | R393~R410 逐轮核销；G11~G18 闭环情况；native 冒烟（若环境已补齐 native-image 则真跑，否则如实记缺口） |
| R412 | 一致性 | 文档同步 + 版本推进（notes/352） | 三处同步；按 SRS 版本推进规则判定是否推 v0.48+；"当前位置"行更新 |

## 5. 明确不纳入（含理由，避免重复评估）

| 项 | 理由 |
|---|---|
| G7 LSP 诊断 | 自研 LSP 客户端成本高，收益集中在 IDE 形态；维持上一阶段判断 |
| G10 多端交付（Web/Desktop/IM）、皮肤、国际化、diff 视图、对话分叉 | 与"终端优先"定位冲突或需前端资产 |
| 多工作区、挂载池、扩展 SPI、ACP、SDK 嵌入 | 依赖 Solon/solon-ai 内核，搬不动；本仓零依赖不可用 |
| 多模态/图片输入、原生目录选择器、自动更新检测 | 终端形态收益低或非刚需 |
| RAG / 代码向量索引 | soloncode-ref 核心亦未内置（`CodeSearchTool` 已于 v4.11 移除），无参照可学 |
| G22 代码扫描、G20 市场、G21 快照、G23 MCP 反向 request | 候选池，**未排入本 20 轮**；待段二盘点后视收益再定 |

## 6. 取舍原则（冲突时按此排序）

1. **真实环境可用性 > 能力数量**：G12 代理、G13 超时、G14 新模型兼容是"不用就坏"的底座，
   优先级高于任何炫技能力
2. **零依赖 + native 兼容**是一票否决项
3. 与既有能力重叠的（G22 vs RepoMap）必须先核对，不得并行造轮子
4. 盘点无可闭环项时如实记录，不硬造工作
