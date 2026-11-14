# 架构总览

> 本文面向**第一次读本仓库代码的人**。目标是让你在 30 分钟内建立起"代码地图 + 数据流 + 关键不变量"的整体认知。
>
> - 想知道**某个决策为什么这么做** → 看 [design/](design/) 下的 ADR
> - 想知道**某个功能是照着谁学的** → 看 [notes/](notes/) 下的学习笔记
> - 想**动手改代码** → 看 [开发指南.md](开发指南.md)
> - 想知道**当前还有哪些没解决** → 看 [OPEN-ITEMS.md](OPEN-ITEMS.md)(单一挂账来源)
> - 想看**最近四批审查报告** → [批次1](code-review-2026-11-14-批次1-挂账核实与修复.md) ·
>   [批次2](code-review-2026-11-14-批次2-并发与生命周期.md) ·
>   [批次3](code-review-2026-11-14-批次3-协议数据面与根治可行性.md) ·
>   [批次4](code-review-2026-11-14-批次4-文档口径与决策收口.md)
> - 想知道**需求与验收标准** → 看 [srs.md](srs.md)

---

## 1. 设计目标与约束

jClaudeCode 是用 Java 复刻 Claude Code 的终端 AI 编码 Agent。三条贯穿全局的约束决定了架构形态：

| 约束 | 具体体现 |
|---|---|
| **零第三方运行时依赖** | 只有 Jackson（JSON）、JLine（终端）、JNA（runtime）。MCP 客户端、SSE 解析、TUI 渲染、压缩策略**全部自研** |
| **可原生编译** | 要能被 GraalVM `native-image --no-fallback` 编译成单文件二进制（冷启动 ~42ms）。因此**禁用反射**（`reflect-config.json` 是空数组），也避免运行期动态类加载 |
| **文档先行** | 每个功能先有 SRS 条目 + ADR 决策 + 学习笔记，再写代码。代码里大量注释指向 `notes/NN` 与 `FR-NN` |

---

## 2. 分层与包职责

```
┌──────────────────────────────────────────────────────────────┐
│  入口层   Main → Cli（交互 REPL / headless -p / --resume）      │
│           Fullscreen（全屏 TUI，JLine3 + 自研差分渲染）          │
└───────────────────────────┬──────────────────────────────────┘
                            │
┌───────────────────────────▼──────────────────────────────────┐
│  编排层   loop/AgentLoop  一轮 turn 的完整生命周期               │
│           ├─ loop/AutoCompactor    全量 LLM 摘要压缩            │
│           ├─ loop/MicroCompactor   就地清除旧工具结果            │
│           ├─ loop/TokenEstimator   token 估算（决定何时压缩）     │
│           ├─ loop/SystemPrompts    系统提示词分层组装            │
│           └─ loop/Approver / ToolObserver  审批与观测回调         │
└──────┬─────────────────────────────┬──────────────────────────┘
       │                             │
┌──────▼──────────────┐   ┌──────────▼─────────────────────────┐
│  模型层 llm/         │   │  工具层 tool/                        │
│  ChatProvider 接口   │   │  Tool 接口 + 14 个内置工具            │
│  ├ AnthropicProvider │   │  ├ PermissionGate   权限裁决         │
│  └ OpenAICompat      │   │  ├ SettingsManager  分层规则文件      │
│      Provider        │   │  ├ PathSafety       越界防护         │
│  WithRetry 重试策略   │   │  ├ ShellRunner      跨平台 shell     │
└──────────────────────┘   │  └ FileStateCache   read-before-write│
                           └──────────┬──────────────────────────┘
                                      │（MCP 工具也注册进同一 registry）
┌─────────────────────────────────────▼──────────────────────────┐
│  MCP 层 mcp/  JsonRpcClient（协议）→ Transport                   │
│               ├ StdioTransport     子进程 stdio                  │
│               └ HttpTransport      Streamable HTTP / 旧 HTTP+SSE│
└─────────────────────────────────────────────────────────────────┘

贯穿层：model/（中立消息模型）· session/（JSONL 持久化）· tui/（渲染）
```

| 包 | 职责 | 关键类 |
|---|---|---|
| `dev.jclaudecode` | 进程入口 | `Main`（参数透传、退出码）、`Cli`（REPL / headless / resume）、`SlashCommands`（28 条斜杠命令的单一来源，R527 起 REPL 与 TUI 共用） |
| `loop` | Agent 循环编排 | `AgentLoop`、`AutoCompactor`、`MicroCompactor`、`TokenEstimator`、`SystemPrompts` |
| `llm` | 模型供应商抽象 | `ChatProvider`、`AnthropicProvider`、`OpenAICompatProvider`、`WithRetry` |
| `tool` | 工具框架 + 内置工具 | `Tool`、`ToolRegistry`、`PermissionGate`、`PathSafety`、14 个内置工具(Bash/Read/Edit/Write/Glob/Grep/RepoMap/memory/Todo/WebFetch/WebSearch/task/Goal/ToolSearch;Goal 于 goal 模式激活时动态注册) |
| `mcp` | MCP 客户端 | `McpClient`、`JsonRpcClient`、`Transport`、`HttpTransport`、`StdioTransport` |
| `model` | 中立消息模型 | `Message`、`ContentBlock`、`Role` |
| `session` | 会话持久化 | `Session`（JSONL 追加 + compaction 记录） |
| `tui` | 终端 UI | `Fullscreen`（事件循环）、`Layout`（纯函数渲染）、`UiState`、`Keys`、`Palette`、`Tui`（协议无关渲染接缝）、`MarkdownHighlighter` |

---

## 3. 一次对话的完整数据流

以用户输入"把 README 标题改掉并验证"为例：

```
① 用户输入
   Cli/Fullscreen 读取一行 → AgentLoop.runOnce(userText, listener)

② 组装请求
   SystemPrompts.build()  系统提示词（默认层 + 项目层 + 动态层）
   Session.messages()     历史消息
   TokenEstimator         估算 token → 若逼近上限先压缩
   ToolRegistry.all()     工具 schema（发给模型的能力清单）

③ 调模型（流式）
   ChatProvider.stream(TurnRequest, listener)
     → HTTP SSE → AnthropicProvider 解析事件
     → 增量文本经 listener.onTextDelta 实时推给 TUI
     → 返回 AssistantTurn（内容块 + 停因）

④ 判定
   stopReason == "tool_use" ? → ⑤
   否则 → 返回文本，本轮结束

⑤ 权限裁决（每个 tool_use 一次，AgentLoop.preflight）
   PermissionGate.check(工具名, 主要参数值, ...)
     → DENIED  → 结果标 is_error，让模型自己改策略
     → ALLOWED → ⑥
     → ASK     → 交互层弹 y/s/p/n；headless 默认拒绝

⑥ 执行
   一批工具全部 readOnly ? 虚拟线程池并行 : 串行
   Tool.invoke(ctx, input) → ToolResult（纯文本）
     异常统一转 is_error 的 tool_result，不让异常炸穿循环

⑦ 回填与落盘
   ToolResult 包装成 ContentBlock.ToolResult
   → 追加为一条 user 消息 → Session.add() 立即落盘 JSONL
   → 回到 ②，直到 stopReason != tool_use 或达到 max_turns
```

**关键设计**：工具结果**不中断循环**，而是作为 `is_error` 反馈给模型，让它自己调整策略（换参数、换工具、换思路）。这是 Agent "自主性"的来源——权限拒绝、文件不存在、命令失败，全部走同一条反馈通路。

---

## 4. 关键抽象

### 4.1 `Tool` — 工具契约

```java
ToolSpec spec();                                  // 声明式契约（JSON Schema）
ToolResult invoke(ToolContext ctx, JsonNode input);
```

- `spec()` 是**纯函数**，一轮里会被反复调用（取 schema、检索、日志），不能做 IO
- `invoke` 收到的参数**只有"过了 schema 校验"的弱保证**，实现必须自己判空/判越界
- 失败一律抛 `ToolException` 并给出**模型能读懂、能据以纠正**的消息

### 4.2 `ChatProvider` — 模型抽象

```java
ProviderInfo info();
AssistantTurn stream(TurnRequest request, Listener listener);
```

各家协议差异（Anthropic SSE vs OpenAI chat completions、工具调用格式）全部由实现类抹平，`AgentLoop` 只认识中立模型。

### 4.3 `Transport` — MCP 传输抽象

```java
void send(String jsonLine);
String receiveLine();   // 返回 null 表示流已关闭
void close();           // 幂等
```

三种实现：stdio 子进程、Streamable HTTP（新协议）、旧 HTTP+SSE（探测失败自动降级）。

### 4.4 `Message` / `ContentBlock` — 中立消息模型

不绑定任何厂商格式。`ContentBlock` 有 Text / ToolUse / ToolResult 等子类型，与 Anthropic 请求形态天然兼容，将来接其他厂商只需在 Provider 层做映射。

---

## 5. 并发模型

| 线程 | 职责 | 生命周期 |
|---|---|---|
| 主线程 | TUI 渲染 / REPL 读键 | 全程 |
| worker 线程 | `AgentLoop.runOnce`（一次用户提交一个） | 一次提交 |
| 虚拟线程池 | 并行执行一批只读工具（`AgentLoop.executeBatch`） | 一批调用 |
| Bash 捕获线程 ×2 | 分别排空子进程 stdout / stderr（daemon） | 一条命令 |
| MCP LEGACY 读线程 | 旧 HTTP+SSE 长连读取（有界线程池） | 一个 server |
| MCP GET 下行守护线程 | Streamable HTTP 的 GET SSE 流（`jcc-mcp-get-stream`），帧入推送队列；服务端拒绝（405/404）时静默不开 | 一个 server |
| MCP stdio 读超时虚拟线程 | `receiveLine` 的限时等待（超时即置通道失效，防双线程错读） | 一次读取 |

**并行判据**：`ToolSpec.readOnly()` 为 true 且同一批全部只读，才并行；否则串行。

> ✅ **已修复(notes/342 轮16)**:`UiState` 曾因 `addToolEvent` 锁 `toolEvents`、渲染锁 `state` 两把锁无互斥,并发压测(`UiStateConcurrencyTest`)复现过 `ConcurrentModificationException`;现已统一为同一把锁(`synchronized (state)`),回归由该压测锁定。历史背景见 [代码审查报告](代码审查报告-2026-09-07.md) §4 第 13 项。

---

## 6. 状态与持久化

| 状态 | 位置 | 说明 |
|---|---|---|
| 会话消息 | `~/.jcc/projects/<项目>/<会话>.jsonl` | **每条消息立即落盘**，崩溃可恢复 |
| 权限规则 | `<JCC_HOME\|家目录>/.jclaudecode/settings.json`（全局）→ `<cwd>/.jclaudecode/settings.json`（项目）；旧 `.jcc/settings.json` 双读兼容 | 列表合并、deny 优先；写永远落 `.jclaudecode/` |
| "本次会话允许" | 内存 `PermissionGate.sessionAllows` | 不落盘 |
| 文件读取状态 | 内存 `FileStateCache`（路径 → mtime + size + 内容 SHA-256 指纹） | 支撑 Edit 的 read-before-write 校验；指纹挡"同大小改写/mtime 粒度粗"两类漏检（R497） |
| MCP 配置 | `<cwd>/.mcp.json` | 启动时读取 |

---

## 7. 关键不变量（改动前必读）

这些是**跨模块的隐式契约**，破坏它们会导致难以定位的 bug：

1. **`assistant` 消息里的 `tool_use` 必须紧随配对的 `tool_result`。**
   Anthropic API 强制要求，违反直接 400。`max_turns` 退出、异常中断、预算熔断、取消等所有出口均已由孤儿回填覆盖（`backfillOrphanToolResults`，notes/336/R502）；新增出口时必须同样补齐配对，resume 侧也有兜底修复（`repairOrphanToolUses`）。

2. **`Layout.compose(height, ...)` 必须返回恰好 `height` 行，末行固定为输入行。**
   `Fullscreen` 依赖此不变量做光标定位。工具面板展开、`height` 过小时最容易破坏。

3. **任何文件写入前必须过 `PathSafety`。**
   且不能只做词法 `normalize()`——必须解析真实路径，否则符号链接可逃出工作目录。目录树遍历（Grep/Glob/RepoMap）同样要做真实路径锚定，且要防 Windows junction（`isSymbolicLink` 对 junction 返回 false，R521/notes/430）。

4. **Edit 必须先 Read。**
   `FileStateCache` 记录 `(mtime, size, 内容指纹)`，Edit 时校验文件未被外部改动，防止覆盖丢失；指纹缺失（超大文件/读失败）时退回 mtime+size 口径。

5. **工具失败不要抛底层异常，转为 `is_error` 的 `tool_result`。**
   `AgentLoop.invokeTool` 除 `InterruptedException` / `ToolException` / `IOException` 外还有 `RuntimeException` 兜底（round 400），不会炸穿循环——但兜底文案只有异常类名，模型难以据以纠正，故实现仍应主动抛带可读消息的 `ToolException`。

6. **公开方法的 Javadoc 要与实现一致。**
   已多次发现注释描述与实际行为不符（如 `GlobTool` 声称按路径排序、实际按文件名）。

---

## 8. 已知设计取舍

| 取舍 | 原因 | 代价 |
|---|---|---|
| 自研 MCP 客户端而非用 SDK | 零第三方依赖 + 可原生编译 | 协议边缘情况需自己踩 |
| token 用码点分类估算而非真分词器 | 原生编译下不引入分词库 | CJK ~1.2 字符/token 逐字符折算，中文误差 ±30%(NFR-10);早期统一按字符数/4 时低估 3~6 倍、压缩触晚,已由 round 32 修订 |
| 工具结果纯文本化 | 模型消费简单、可截断 | 结构化信息丢失（大输出走 `TruncateService` 截断） |
| 权限规则只支持 `Tool` / `Tool(exact)` / `Tool(prefix *)` | 简化版，够用 | **不支持** wrapper 剥离（`bash -lc "…"` 里的命令需按原样写规则）。复合命令拆分**已实现**(`PermissionGate.COMMAND_CONNECTOR` + `anySegmentDenied` / `allSegmentsAllowedByRules`;连接符含 `&&`/`\|\|`/`;`/`\|`/`&`/换行——`&` 为 R533 补,引号内的连接符按数据不拆段为 R534 定),原文此处写"不支持"已过时 |
| 会话目录名做字符净化 | 路径要能当文件名 | **非 ASCII 路径会碰撞**（如 `D:\项目` 与 `D:\测试` 都变成 `D__`） |
| 测试以行为断言为主,不追求覆盖率数字 | 行覆盖不能证明关键路径被验证 | **上游装配点可能长期 0 覆盖而不自知**:`e305787` 里 `input_json_delta` 在 1052 个测试中 0 次出现,一个让所有流式工具调用失效的缺陷照样全绿。判定盲区要看装配点的协议字面量是否被引用,详见 [README 已知限制](../README.md#覆盖率不等于验证) |

完整清单与修复建议见 [代码审查报告-2026-09-07.md](代码审查报告-2026-09-07.md) §4。
