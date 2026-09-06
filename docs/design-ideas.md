# jClaudeCode —— Java 版 Claude Code:设计思路

> 状态:思路稿(未写代码)
> 日期:2026-09-06

## 1. 这是什么

用 Java 实现一个终端里的 AI 编程助手,行为对标 Claude Code:它能读项目、改代码、跑命令,通过"让大模型循环调用工具"的方式替你完成开发任务。

不是去抄 Claude Code 的 UI,而是复刻它的**内核闭环**。

## 2. 拆解:Claude Code 的"魂"是什么

先别把它想成"抄一个产品",拆开看是三块东西,难度差别巨大:

| 模块 | 是什么 | 难度 | Java 里怎么搞 |
|---|---|---|---|
| **Agent loop** | 循环:历史 → LLM(带工具定义)→ 流式解析出 `tool_use` → 本地执行 → 把 `tool_result` 塞回历史 → 继续,直到模型说"干完了" | 心脏,但不难,几百行能跑通 | 零框架:`java.net.http.HttpClient` + JSON 库 + SSE 解析 |
| **Tools** | 读写文件、grep/glob、跑命令(带权限确认) | 中等 | `java.nio.file` + `ProcessBuilder`,JDK 原生顺手 |
| **Context 管理** | token 预算、超了把旧对话**压缩成摘要**继续干(condense) | 最难,也最容易被忽略 | 全自己写,没有现成轮子 |

**关键判断:先把 "Agent loop + Tools" 跑成一个能用的闭环,再碰 TUI、权限、压缩。**
市面上 90% 的"XX版 Claude Code"死在第一关:tool_use 的解析/拼装搞不干净,或者流式事件拼错,loop 转不起来。

## 3. 为什么用 Java(真卖点,不是自虐)

- **GraalVM native-image**:编译成单文件二进制,启动毫秒级。顺手解决 Node 版吃几百 MB 内存、启动慢的痛点 —— 可吹的差异化。
- **虚拟线程(Loom)**:多会话并行跑 agent 很自然,每个会话挂个 vthread,阻塞 I/O 不浪费线程,同步代码写异步效果。
- **强类型 tool schema**:工具定义从手搓 JSON Schema 变成 Java `record` → 自动生成 schema;`tool_use` 解析回来也强类型,不容易错。
- **MCP**:有官方 Java MCP SDK,Java 当 MCP host/client 是顺路的事,不用手拼 JSON-RPC。
- **生态成熟**:JLine3(工业级终端输入/补全)、Lanterna(终端 GUI)、Jackson/JSON-B、SSE 有现成解析思路。

## 4. 目标分层(想清楚再动手)

1. **学习型**:吃透 agent 原理 —— 架构糙一点无所谓,重点是 loop 转起来、能看到每次 tool 调用。
2. **工具型**:真日常干活 —— context 管理、TUI、权限从第一天就当正经模块设计。
3. **产品型**:开源项目,要跟 claude code 掰手腕 —— 需要 MCP、多 provider、hooks、plan mode 全都要。

> 建议:先奔学习型去,但模块边界按"以后能升级"切。这个文档按"工具型"的野心来规划模块。

## 5. 架构草图

```text
┌─────────────────────────────────────────────────┐
│                     TUI 层                       │
│        (MVP: JLine 单行输入 + 文本回显)           │
└──────────────────────┬──────────────────────────┘
                       │
┌──────────────────────▼──────────────────────────┐
│                Agent Loop(核心)                  │
│  构建请求 → 流式接收 → 解析事件 → 分派工具 →      │
│  拼回 tool_result → 判断是否继续 → …             │
└───────┬───────────────────────────┬─────────────┘
        │                           │
┌───────▼──────────┐      ┌─────────▼─────────────┐
│   Model API 层    │      │      Tool 层           │
│  (interface)      │      │  Bash / Read / Edit / │
│  └ Anthropic 实现 │      │  Glob / Grep …        │
└───────────────────┘      └───────┬───────────────┘
                                    │
                     ┌──────────────▼──────────────┐
                     │    Context 管理(可插拔)      │
                     │   会话持久化 / 压缩 / 恢复    │
                     └─────────────────────────────┘
```

依赖方向:**TUI → Agent Loop → {Model API, Tools}**,Context 管理被 Loop 引用。不允许反向依赖。

## 6. 核心技术点

### 6.1 Agent Loop(心脏)

```
while (true):
    messages = buildMessages()            # 系统提示 + 历史 + 工具结果
    stream = model.stream(messages, tools)
    for event in stream:
        if event == text_delta:    渲染给用户
        if event == tool_use:      累积参数(可能跨多个事件)
    if 本轮没有 tool_use: break            # 模型认为干完了
    for toolCall in toolCalls:
        result = toolRegistry.invoke(toolCall)   # 含权限确认
        messages.add(tool_result(toolCall, result))
```

要处理的坑:
- **SSE 流式事件拼装**:Anthropic 的流按 `content_block_start / content_block_delta / content_block_stop / message_delta` 组织,`tool_use` 的 JSON 参数是分片来的,要正确地累积解析。
- **多 tool_use 一轮并行执行**:模型可能一轮里要 2~3 个工具(读 3 个文件),要并行调度。
- **stop_reason 判断**:`tool_use` → 继续;`end_turn` → 结束。超长输出 / max_tokens 命中要处理。
- **可中断**:用户 Ctrl+C 时,当前 tool 执行要能安全终止。

### 6.2 工具设计

用 record + 注解定义 schema:

```java
record Bash(String command, String description) { }   // → JSON Schema,自动生成

@Tool("在 shell 中执行命令,注意工作目录与权限")
record BashTool(@Param(desc = "要执行的命令") String command) { }
```

Tool 层直接对应 `java.nio.file`(Read/Edit/Glob/Grep)+ `ProcessBuilder`(Bash)。Edit 要带行号/偏移的"精确补丁"语义,别让模型重写整个文件(那是 Claude Code 高效的关键之一)。

### 6.3 Context 管理(拉开差距的地方)

- 每轮统计输入 token;接近预算上限时,把**最老的对话段压缩成一段摘要**再继续 —— 而不是简单截断丢历史。
- 压缩用什么:让模型自己总结(贵但效果好),或先给摘要留好固定 token 份额。
- 会话落盘成 JSONL,支持 `--resume` 恢复、`/compact` 手动压缩。

### 6.4 权限模型

- 默认**只读工具全自动**,写文件 / 跑命令按白名单:`--dangerously-skip-permissions` 一键放行,否则逐条确认(可"本次会话都允许")。
- 这是安全底线,也是产品"可信任度"的来源。

## 7. 技术选型建议(MVP)

| 项 | 选型 | 理由 |
|---|---|---|
| JDK | 21+(LTS) | 虚拟线程正式版 |
| 构建 | Maven 或 Gradle(单模块起步) | 均可,顺手为主 |
| HTTP/流式 | JDK `HttpClient` | 零依赖,SSE 手动解析(先不引 SSE 库,搞懂再换) |
| JSON | Jackson | 生态最大,schema 生成/解析都熟 |
| CLI 输入 | JLine3 | readline 级体验,未来 TUI 的地基 |
| 终端渲染 | MVP 纯 ANSI 文本;后续 Lanterna | TUI 是第二阶段的事 |
| 打包 | 先普通 jar;成熟后 GraalVM native-image | 差异化卖点,别一开始就背 native 兼容的包袱 |
| 模型 | MVP 只接 Anthropic Messages API,API 层留 interface | 一条线打穿,别一上来做多 provider |

## 8. 建议路线图

- **v0.1(跑通闭环)**:JLine 输入 → Anthropic 流式 → Bash/Read/Edit 三个工具 → 能看到它自己改文件。验证标准:能在这个仓库里让它自己加个功能。
- **v0.2(会记事儿)**:会话 JSONL 持久化、`--resume`、自动压缩(condense)。
- **v0.3(敢放权)**:权限白名单、只读自动/写命令确认、plan mode(先出方案再动手)。
- **v0.4(能长大)**:MCP client、多 provider、hooks、GraalVM native 打包。

## 9. 还没定的开放问题

1. 目标定位:学习练手 / 日常工具 / 开源产品?(决定架构保守度和模块取舍)
2. 模型:MVP 先 Anthropic 直连,还是先做 provider 抽象?
3. TUI 野心:纯文本回显够不够,还是很快要区块式渲染?
4. 用什么包名 / 项目名展示?(repo 名已是 j-claude-code)
5. 作者对 Java 哪块最熟 —— 影响分工与讲解深度。
