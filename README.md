# jClaudeCode

用 Java 实现的**终端 AI 编程助手**(Java 版 Claude Code):在本地代码仓库里,通过多轮
"思考 → 调用工具 → 看结果"的自主循环,帮你读代码、精确改文件、跑命令与测试。

> **项目状态:v0.4(161 轮;MCP 全传输 + GET 下行长连 + CJK 估算修复 + 错误自动重试 + 测试接缝 + /init + 工具延迟加载 + Session 容错 + 状态行消息数/工具耗时 + ToolSearch 稳定排序 + 会话 meta cwd 校验 + JCC_SESSION_MAX_LINES/OLD_DAYS 可配置 + 会话龄显示 + 空输入提示 + MCP 资源/提示词消费;GraalVM 原生构建打通)。**
> 这是一个**文档先行、学习驱动**的项目:需求见 SRS,设计决策见 ADR,输入来源见学习笔记,
> 全部按"先学透再动手"的节奏推进 —— 详见 [docs/工程记录-迭代过程.md](docs/工程记录-迭代过程.md)。

## 特性(v0.1+)

- **Agent loop**:流式对话循环,模型自主调用工具直到任务完成;支持 `max_turns` 防失控、Ctrl+C 中断;**并行工具执行**:单轮多个只读工具虚拟线程并发,写工具串行,结果按原顺序回填
- **8 个内置工具**:`Bash`(执行命令;`timeout` 参数,默认 120s 上限 600s,`JCC_BASH_DEFAULT/MAX_TIMEOUT_MS` 可覆盖) · `Read`(读文件/列目录) · `Edit`(精确替换,read-before-write + mtime 校验;单轮多 Edit 即多文件批量修改) · `Write`(新建/覆盖) · `Glob`(按模式找文件) · `Grep`(正则搜内容) · `RepoMap`(仓库结构图) · `ToolSearch`(按名称/描述检索全部工具,工具多时避免选错)
- **权限门**:只读自动放行,写/命令默认确认;支持 `--dangerously-skip-permissions`;权限拒绝时模型能自主调整策略
- **plan mode**:`/plan` 或 `--plan` 进入只读规划模式(写工具一律拒绝,只读探索 + 文本计划),轮末询问批准后退出并执行
- **权限规则文件**:分层设置(`~/.jcc/settings.json` 全局 → `<cwd>/.jcc/settings.json` 项目,列表合并、deny 优先);交互四档决策 **y=允许一次 / s=本次会话 / p=永久允许(仅 Bash,写入项目设置) / n=拒绝**
- **工具内 ask**:工具可动态请求权限(如 Read 越界读取),回调走权限门+决策;headless 默认拒绝
- **会话持久化**:每条消息先落盘 JSONL(`~/.jcc/projects/<项目>/<会话>.jsonl`),崩溃可恢复
- **自动压缩**:上下文超窗自动触发 —— 微压缩(清旧工具结果)兜不住时走全量 LLM 总结,**交接文档式摘要**继续对话;`/compact` 手动触发
- **双 Provider**:`ChatProvider` 抽象 + Anthropic 和 OpenAI 兼容适配器(经 sensenova 验证可跑通)
- **模型切换**:`--model <name>` 启动指定;会话内 `/model <name>` 立即切换;resume 沿用原模型
- **分层系统提示词**:`--system-prompt <file>` 覆盖内置默认;settings `system_append` 追加;每轮注入 {cwd, platform, date}
- **MCP 全传输客户端**:读 `.mcp.json` 配置;自研 stdio + Streamable HTTP(新,POST SSE 流内插发通知容忍)+ HTTP+SSE(旧 2024-11-05,探测自动降级);resources/prompts 消费包装为工具;权限门确认(官方安全强制);零第三方依赖
- **区块式 UI v0.1**:每条消息一个彩色标题区块,工具行缩进,状态行;`JCC_ANSI=0` 降级纯文本
- **全屏 TUI(v0.4)**:JLine3 + 自研行缓冲差分渲染;alt-screen 全屏;权限弹窗 + 主题 + 斜杠命令;`JCC_TUI=0` 降级区块 CLI
- **GraalVM 原生打包**:`mvn -Pnative` → `jcc.exe` 单文件二进制(冷启动 ~42ms);反射配置最小化(守护测试防静默引入未配置反射)
- **headless 预留**:`-p` 单次执行,输出 JSON,可供 CI 使用;**需搭配 `--dangerously-skip-permissions`**
- **TruncateService**:公共输出截断服务,超限落盘给路径

## 快速开始

要求:JDK 21+、Maven 3.9+。支持的环境变量见 `.env.example`。

```bash
# 构建(产出 target/jcc.jar,~2.3MB)
mvn -q -DskipTests package

# 设置 API Key(仅从环境变量读取)
export OPENAI_API_KEY=sk-xxx
export OPENAI_BASE_URL=https://...
export OPENAI_MODEL=your-model
export JCC_PROVIDER=openai

# 交互模式
java -jar target/jcc.jar

# headless 单次执行(输出 JSON)
java -jar target/jcc.jar -p "帮我看看这个仓库结构"

# 需要自主改文件/跑命令时(危险,慎用)
java -jar target/jcc.jar -p "修改 README" --dangerously-skip-permissions

# 原生二进制(需 GraalVM + VS2022 Build Tools)
mvn -Pnative -DskipTests package
java -jar target/jcc.exe --help
```

环境变量:

| 变量 | 说明 |
|---|---|
| `JCC_PROVIDER` | `anthropic`(默认)或 `openai`(OpenAI 兼容) |
| `ANTHROPIC_API_KEY` | Anthropic API Key |
| `ANTHROPIC_MODEL` | Anthropic 模型名,默认 `claude-sonnet-4-6` |
| `OPENAI_API_KEY` / `OPENAI_BASE_URL` / `OPENAI_MODEL` | OpenAI 兼容端点配置 |
| `JCC_CONTEXT_LIMIT` | 上下文上限 token(默认 200000) |
| `JCC_AUTO_COMPACT_BUFFER` | 压缩安全垫 token(默认 20000) |

## 文档导航

**新人建议阅读顺序**：[ARCHITECTURE](docs/ARCHITECTURE.md)（建立整体认知）→ [开发指南](docs/开发指南.md)（动手改代码）→ [srs](docs/srs.md)（需求细节）→ [ADR](docs/design/)（逐个决策的来龙去脉）。

| 文档 | 内容 |
|---|---|
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | **架构总览**:分层与包职责、一次对话的完整数据流、并发模型、关键不变量、已知设计取舍 |
| [docs/开发指南.md](docs/开发指南.md) | **开发者手册**:构建/测试/调试、四个扩展点教程(加工具 / 加 Provider / 加传输 / 加斜杠命令)、编码规范、提交前检查清单 |
| [docs/srs.md](docs/srs.md) | **SRS v0.8**:功能需求 + 非功能需求 + 验收标准 —— 一切开发的唯一依据 |
| [docs/design/](docs/design/) | **ADR-001~011**:数据模型 / Provider 抽象 / 工具权限 / 上下文压缩 / MCP 客户端 / GraalVM / 全屏 TUI / MCP HTTP 传输 / MCP resources·prompts / 系统提示词分层 |
| [docs/notes/](docs/notes/) | **学习笔记 00~31**:概念地基、压缩与工具契约、权限官方口径、源码精读、MCP 传输、TUI 测试策略、Bash 超时、ToolSearch、并行工具执行等 |
| [docs/代码审查报告-2026-09-07.md](docs/代码审查报告-2026-09-07.md) | **代码审查**:JDK21 兼容性、测试覆盖度、阿里手册规范;含已修 20 项与遗留 14 项缺陷清单 |
| [docs/工程记录-迭代过程.md](docs/工程记录-迭代过程.md) | 多轮迭代的完整过程记录 |

## 代码结构

```
src/main/java/dev/jclaudecode/
├── Main.java / Cli.java          # 入口 + CLI(交互/headless/resume)
├── loop/                          # AgentLoop(主循环+权限+max_turns+微压缩)
├── llm/                           # ChatProvider + Anthropic/OpenAI 适配 + WithRetry
├── model/                         # ContentBlock / Message / Role
├── session/Session.java           # JSONL 持久化 + 原子写入
├── mcp/                           # MCP 客户端
│   ├── McpClient.java             # 握手 + tools/resources/prompts 消费
│   ├── JsonRpcClient.java         # JSON-RPC 2.0 协议层
│   ├── Transport / StdioTransport / HttpTransport(双模式探测)
│   ├── McpTool / McpResourceTool / McpPromptTool  # 三种包装工具
│   ├── McpConfig(.mcp.json 解析) / Transports(传输工厂)
│   ├── SseFrameParser             # SSE 帧解析器(纯函数)
│   └── McpProtocolException
└── tool/                          # 工具框架
    ├── PermissionGate / SettingsManager(权限规则)
    ├── 8 个内置工具: Bash / Read / Edit / Write / Glob / Grep / RepoMap / ToolSearch
    ├── PathSafety(越界防护) / ShellRunner(跨平台 shell) / FileStateCache(read-before-write)
    ├── TruncateService(输出截断)
    └── ToolRegistry / ToolResult / ToolSpec / ToolException
```

> 更详细的分层说明、数据流与关键不变量见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)。

## 迭代过程

本项目用**学习→开发→实现→再学习**的循环推进,已完成 27 轮:

| 轮次 | 主题 | 轮次 | 主题 |
|---|---|---|---|
| 1 | 概念地基 + SRS + ADR 001~004 | 15 | 全屏 TUI 选型规划 |
| 2 | 源码深度解析 + SRS 升级 | 16~18 | SP2a/b/c 全屏 TUI 实现 |
| 3 | 真机验证(sensenova) | 19 | GraalVM 原生构建链路打通 |
| 4 | Edit 超时根因排查 | 20 | MCP Streamable HTTP 传输 |
| 5 | 全工具真机验证 | 21 | MCP resources/prompts 消费 |
| 6 | Java 生态学习 | 22 | 旧 HTTP+SSE 兼容设计 |
| 7 | --resume + token 估算 | 23 | 旧 HTTP+SSE 探测降级实现 |
| 8 | TokenEstimator + MicroCompactor | 24 | POST SSE 多帧修复 + MCP 真机报告 |
| 9 | 完整摘要压缩(AutoCompactor) | 25 | plan mode(规划→确认→执行) |
| 10 | 权限规则文件 + 工具内 ask | 26 | 系统提示词分层 + tui 策略 + native 守护 |
| 11 | --model + /model + session_meta | 27 | A 级:批量编辑守护/Bash 超时上限/ToolSearch/并行执行 |
| 12 | MCP client(stdio) | 28 | 错误处理与重试:HttpStatusException/WithRetry 接线/SSE error 帧/max_turns 孤立 tool_use |
| 13 | 区块式 UI 零依赖渲染 | 29 | 测试接缝:Provider 包私有构造器/CliConfig+parseArgs 纯函数/runRepl 抽取 |
| 14 | GraalVM native profile | 30 | 错误处理落地:重试链接线 + SSE error 帧 + 孤立 tool_use 修复(notes/32) |
| | | 31 | 可测性:llm 68%/cli 52% 覆盖率达标(notes/33) |
| | | 32 | CJK token 估算:码点分类 + OVER_LIMIT 可达(notes/34) |
| | | 33 | 文档对齐收尾(PLAN.md 确认/编号规范/README 工程记录同步) |
| | | 34 | MCP GET 下行长连(NEW 模式握手后开 GET 流接收 server 推送;405 降级;JCC_MCP_GET_STREAM 开关) |
| | | 35 | /init 脚手架命令:创建 .jcc/settings.json + .mcp.json 默认模板 |
| | | 36 | /help 文档刷新(补全遗漏命令/环境变量) |
| | | 37 | ToolSearch 匹配度排序(精确→名称→描述三级) |
| | | 38 | TruncateService 路径可读(relativePath 辅助) |
| | | 39 | 环境变量验证(Provider 与 API key 预检) |
| | | 40 | .env.example 文件(14个 env var 完整清单) |
| | | 41 | MCP 推送消费(drainPush:notification→日志/request→警告) |
| | | 42 | PermissionGate 正则规则(/regex/ 形式) |
| | | 43 | /compact 压缩统计(CompactStats: before/after/savedPct) |
| | | 44 | Markdown 代码块高亮(MarkdownHighlighter) |
| | | 45 | /theme 命令(会话内切换 plain/default) |
| | | 46 | System prompt git 上下文(branch+dirty) |
| | | 47 | BashTool 退出码描述(0/1/2/126/127/130/137/255) |
| | | 48 | 工具延迟加载 v1(resolveTools: 阈值50+核心7) |
| | | 49 | /help+env.example 同步(JCC_MAX_DIRECT_TOOLS) |
| | | 50 | ToolSearch 工具数统计(空查询/无匹配/有匹配) |
| | | 51 | Session 损坏行容错(catch Exception+行号警告) |
| | | 52 | /compact 摘要首行输出(firstLine 辅助) |
| | | 53 | AgentLoop 工具执行耗时统计(lastToolDurationMs) |
| | | 54 | Session 消息数统计在状态行(msg: N compact: M) |
| | | 55 | 文档同步 R49-R54(README/工程记录迭代表) |
| | | 56 | /help 最终补全(/theme 补入) |
| | | 57 | BashTool timeout 范围验证(超限截断提示) |
| | | 58 | Session resume 恢复统计(消息数+压缩次数) |
| | | 59 | TokenEstimator 百分比精度(%.1f%%) |
| | | 60 | BashTool description 验证(超长截断/空值回退) |
| | | 61 | /help 紧凑格式(每个命令加用法说明) |
| | | 62 | Session resume 旧文件提示(>30天) |
| | | 63 | max_turns 退出提示文档化 |
| | | 64 | MCP OAuth2.0 学习笔记 |
| | | 65 | 并行工具执行状态提示 |
| | | 66 | /model 提示行(快捷命令提示) |
| | | 67 | ToolSearch 模糊匹配学习笔记 |
| | | 68 | Markdown 高亮语言标签学习笔记 |
| | | 69 | 空会话友好提示 |
| | | 70 | Session 自动分段提示(>500条记录) |
| | | 71 | /init 模板增强(示例 deny/allow 规则) |
| | | 72 | BashTool 命令摘要(长命令截断 50 字符) |
| | | 73 | /model 显示 token 百分比 |
| | | 74 | 空工具调用提示(列出可用工具) |
| | | 75 | Session 路径可读(相对路径显示) |
| | | 76 | /help MCP 配置示例补充 |
| | | 77 | ToolSearch 排序测试覆盖 |
| | | 78 | BashTool 输出显示耗时 |
| | | 79 | Session resume 合并输出 |
| | | 80 | /compact 压缩前后摘要对比 |
| | | 81 | /help JCC_SESSION_OLD_DAYS 补全 |
| | | 82 | BashTool 超时 token 预算说明 |
| | | 83 | /compact 摘要截断120字符 |
| | | 84 | ToolSearch 空查询帮助说明 |
| | | 85 | Session resume 显示天数 |
| | | 86 | /model 可用模型列表 |
| | | 87 | BashTool 退出码描述审计(已覆盖) |
| | | 88 | 会话 meta 记录 cwd + resume 路径校验 |
| | | 89 | ToolSearch 同级别稳定排序 |
| | | 90 | JCC_SESSION_MAX_LINES 可配置阈值 |
| | | 91 | /help 退出码速查表 |
| | | 92 | /help ToolSearch 命令条目 |
| | | 93 | BashTool ASCII '...' 截断标记 |
| | | 94 | /init .mcp.json 服务器说明 |
| | | 95 | /help MCP resources/prompts 能力说明 |
| | | 96 | ToolSearch 描述大小写测试补充 |
| | | 97 | JCC_SESSION_OLD_DAYS 接入 resume 阈值 |
| | | 98 | BashTool timeout 测试覆盖审计 |
| | | 99 | /init allow 示例补全 |
| | | 100 | ToolSearch 空查询帮助测试 |
| | | 101 | /model 无参 token 百分比 |
| | | 102 | Session meta cwd 测试 |
| | | 103 | /help 退出码表测试 |
| | | 104 | BashTool '...' 截断测试 |
| | | 105 | ToolSearch 稳定排序测试 |
| | | 106 | /compact 阈值文案 |
| | | 107 | 会话龄测试 + sessionAgeDays 接缝 |
| | | 108 | 空输入提示测试 |
| | | 109 | /model token 百分比测试 |
| | | 110 | /help ToolSearch 搜索示例 |
| | | 111 | /help BashTool 超时 token 预算说明 |
| | | 112 | BashTool timeout token 说明测试 |
| | | 113 | /model 可用模型断言 |
| | | 114 | /compact beforeSummary 测试 |
| | | 115 | /help 退出码审计 |
| | | 116 | BashTool 截断长度审计 |
| | | 117 | ToolSearch 空查询总数审计 |
| | | 118 | /model 无参完整断言 |
| | | 119 | Session meta cwd 精确断言 |
| | | 120 | /help MCP 格式/能力测试 |
| | | 121 | /init deny 正则示例 |
| | | 122 | /compact 阈值文案审计 |

## 路线图

- **v0.4(当前)**:✅ 全屏 TUI ✅ GraalVM 原生构建 ✅ MCP HTTP 传输 ✅ MCP resources/prompts ✅ 旧 HTTP+SSE 兼容 ✅ plan mode ✅ 并行工具执行 ✅ 错误自动重试 ✅ 测试接缝(llm 68%/cli 52%) ✅ CJK 估算(中文压缩按时触发) ✅ GET 下行长连 ✅ /init 脚手架
- **后续**:TUI 打磨 / MCP OAuth / 工具延迟加载(>100 工具时)/ 打包签名 / MCP 推送消费(server 主动 requests 处理)

## 许可

遵循原仓库模板许可;详见各文件头部与仓库设置。
