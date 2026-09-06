# jClaudeCode

用 Java 实现的**终端 AI 编程助手**(Java 版 Claude Code):在本地代码仓库里,通过多轮
"思考 → 调用工具 → 看结果"的自主循环,帮你读代码、精确改文件、跑命令与测试。

> **项目状态:v0.4(十九轮;**v0.2/v0.3 全部完成;全屏 TUI SP2a/b/c 已实现;GraalVM 原生构建链路打通(Windows 链接待 VS2022 Build Tools)**)。
> 这是一个**文档先行、学习驱动**的项目:需求见 SRS,设计决策见 ADR,输入来源见学习笔记,
> 全部按"先学透再动手"的节奏推进 —— 详见 [docs/工程记录-迭代过程.md](docs/工程记录-迭代过程.md)。

## 特性(v0.1+)

- **Agent loop**:流式对话循环,模型自主调用工具直到任务完成;支持 `max_turns` 防失控、Ctrl+C 中断
- **7 个工具**:`Bash`(执行命令) · `Read`(读文件/列目录) · `Edit`(精确替换,带 read-before-write 与 mtime 校验) · `Write`(新建/覆盖) · `Glob`(按模式找文件) · `Grep`(正则搜内容) · `RepoMap`(仓库结构图)
- **权限门**:只读自动放行,写/命令默认确认;支持 `--dangerously-skip-permissions`;权限拒绝时模型能自主调整策略
- **权限规则文件**:分层设置(`~/.jcc/settings.json` 全局 → `<cwd>/.jcc/settings.json` 项目,列表合并、deny 优先);交互四档决策 **y=允许一次 / s=本次会话 / p=永久允许(仅 Bash,写入项目设置) / n=拒绝**
- **工具内 ask**:工具可动态请求权限(如 Read 越界读取),回调走权限门+决策;headless 默认拒绝
- **会话持久化**:每条消息先落盘 JSONL(`~/.jcc/projects/<项目>/<会话>.jsonl`),崩溃可恢复
- **自动压缩**:上下文超窗自动触发 —— 微压缩视图(清旧工具结果,零成本)兜不住时走全量 LLM 总结,**交接文档式摘要前置 system** 继续对话;压缩点是会话结构的一部分(JSONL 压缩点行,resume 可恢复);`/compact` 手动触发
- **双 Provider**:`ChatProvider` 抽象 + Anthropic 和 OpenAI 兼容适配器(经 sensenova 验证可跑通)
- **模型切换**:`--model <name>` 启动指定;会话内 `/model <name>` 立即切换(会话/历史保留);resume 沿用原会话模型(session_meta 落盘)
- **MCP client**:读 `<cwd>/.mcp.json` 配置,启动时连接外部 MCP server 并把其工具挂进 AgentLoop(工具名 `<server>_<tool>`);自研最小 stdio + JSON-RPC 客户端,零第三方依赖;调用前经权限门确认(官方安全强制)
- **区块式 UI v0.1**:每条消息一个彩色标题区块(┌─ 你 / ┌─ jClaudeCode),工具行绿色缩进,状态行(模型·token·会话);`JCC_ANSI=0`/`NO_COLOR` 降级纯文本;模型输出先清洗 ANSI 再回显
- **GraalVM 原生打包**:`mvn -Pnative -DskipTests package` → `target/jcc.exe` 单文件二进制(冷启动毫秒级);JSON 全程 Jackson tree-model,反射配置最小化
- **全屏区块式 TUI(v0.4 SP2a/SP2b/SP2c)**:JLine3 终端层 + 自研行缓冲差分渲染;alt-screen 全屏(状态栏/消息滚动/输入行/工具面板)、工作线程跑 loop、回调接缝零内核改动;权限弹窗 + 主题(JCC_THEME//theme)+ 斜杠命令提示 + Ctrl+U;`JCC_TUI=0`/非 tty 自动降级区块 CLI
- **headless 预留**:`-p` 单次执行,输出 JSON,可供 CI 使用;**需搭配 `--dangerously-skip-permissions`**
- **TruncateService**:公共输出截断服务,超限落盘给路径(不硬塞上下文)
- **工具内 ask 预留**:`ToolContext.PermissionAsker` 接口(v0.2 将实现工具内动态权限请求)

## 快速开始

要求:JDK 21+、Maven 3.9+。

```bash
# 构建(产出 target/jcc.jar,~2.3MB)
mvn -q -DskipTests package

# 设置 API Key(仅从环境变量读取,绝不入库/入日志)
export OPENAI_API_KEY=sk-xxx           # OpenAI 兼容端点
export OPENAI_BASE_URL=https://...     # 端点地址
export OPENAI_MODEL=gpt-4o-mini        # 模型名
export JCC_PROVIDER=openai             # 切换到 OpenAI 兼容

# 或 Anthropic
export ANTHROPIC_API_KEY=sk-ant-...
export JCC_PROVIDER=anthropic          # 默认,可省略

# 交互模式
java -jar target/jcc.jar

# headless 单次执行(输出 JSON,写操作默认拒绝)
java -jar target/jcc.jar -p "帮我看看这个仓库结构"

# headless 需要自主改文件/跑命令时(危险,慎用)
java -jar target/jcc.jar -p "修改 README 标题" --dangerously-skip-permissions
```

环境变量:

| 变量 | 说明 |
|---|---|
| `JCC_PROVIDER` | `anthropic`(默认)或 `openai`(OpenAI 兼容) |
| `ANTHROPIC_API_KEY` | Anthropic API Key |
| `ANTHROPIC_MODEL` | Anthropic 模型名,默认 `claude-sonnet-4-6` |
| `OPENAI_API_KEY` | OpenAI 兼容端点的 Key |
| `OPENAI_BASE_URL` | OpenAI 兼容端点地址(默认 `https://api.openai.com/v1`) |
| `OPENAI_MODEL` | OpenAI 兼容模型名(默认 `gpt-4o-mini`) |
| `JCC_CONTEXT_LIMIT` | 上下文上限 token(默认 200000),压缩触发阈值的基础 |
| `JCC_AUTO_COMPACT_BUFFER` | 压缩安全垫 token(默认 20000),触发 = 估算 > 上限 - 安全垫 |
| `JCC_COMPACT_KEEP_TOKENS` | 压缩保留尾段预算 token(默认 8000),不足整条往前吞,不拆工具对 |
| `JCC_COMPACT_SUMMARY_TOKENS` | LLM 总结输出上限 token(默认 4096) |

## 文档导航

| 文档 | 内容 |
|---|---|
| [docs/srs.md](docs/srs.md) | **SRS v0.5**:功能需求(每个工具带参数/权限/错误路径)、非功能需求、验收标准 —— 一切开发的唯一依据 |
| [docs/design/](docs/design/) | **ADR-001~004**:数据模型/会话、Provider 抽象、工具框架与权限门、压缩策略 |
| [docs/notes/](docs/notes/) | **学习笔记 01~08**:概念地基、压缩与工具契约、opencode 对照、权限官方口径、源码深度解析、第二轮学习(aider/opencode)、预飞行验证、真机验证复盘 |
| [docs/LEARNING.md](docs/LEARNING.md) | 学习清单与顺序 |
| [docs/PLAN.md](docs/PLAN.md) | 从学习到构建的路线图 |
| [docs/工程记录-迭代过程.md](docs/工程记录-迭代过程.md) | 五轮迭代的完整过程记录 |

## 代码结构

```
src/main/java/dev/jclaudecode/
├── Main.java              # 入口
├── cli/Cli.java           # 交互 CLI + headless(-p)
├── loop/
│   ├── AgentLoop.java     # 核心循环(规范化+权限+max_turns)
│   ├── Approver.java      # 权限确认接口
│   ├── SystemPrompts.java # 默认系统提示词
│   └── ToolObserver.java  # 工具执行观察者
├── llm/
│   ├── ChatProvider.java  # Provider 抽象接口
│   ├── AnthropicProvider  # Anthropic SSE 流式适配
│   ├── OpenAICompatProvider # OpenAI 兼容适配(含 tool_calls 流式)
│   ├── Providers.java     # Provider 工厂
│   └── AssistantTurn/TurnRequest/ProviderInfo
├── model/
│   ├── ContentBlock.java  # Text/Thinking/ToolUse/ToolResult
│   ├── Message.java       # Provider 中立消息
│   └── Role.java
├── session/Session.java   # JSONL 持久化
└── tool/
    ├── Tool.java / ToolSpec / ToolContext(含 PermissionAsker)
    ├── PermissionGate.java # 权限门(deny/ask/allow/只读命令集)
    ├── BashTool / ReadTool / EditTool / WriteTool
    ├── GlobTool / GrepTool / RepoMapTool
    ├── PathSafety / ShellRunner / FileStateCache
    ├── TruncateService.java  # 公共截断服务
    └── ToolRegistry / ToolResult / ToolException
```

## 迭代过程

本项目用**学习→开发→实现→再学习**的循环推进,已完成 9 轮:

| 轮次 | 学习 | 开发 | 实现 |
|---|---|---|---|
| 1 | 官方 docs + claurst spec + opencode compaction | SRS v0.3 + ADR 001~004 | v0.1 骨架(28 文件) |
| 2 | PDF 97 页精读 + 权限/工具官方文档 | SRS v0.4 | RepoMap/TruncateService/askPermission |
| 3 | 真机联调(sensenova) | SRS v0.5 | SystemPrompts/CLI 修复 |
| 4 | Edit 超时根因排查 | 权限拒绝级联修复 | README 更新 |
| 5 | Glob/Grep/RepoMap/权限/多轮验证 | 无代码变更 | 7 工具全验证通过 |
| 6 | Java 生态(LangChain4j/MCP SDK) | WithRetry + Session 原子写入 | v0.2 预备 |
| 7 | Resume 模式 + token 估算 | --resume 功能实现 | Session.resume/listSessions + CLI --resume |
| 8 | Compaction 五层架构(notes/11) | TokenEstimator + MicroCompactor 存根 | 上下文使用率实时显示(修复 Session 原子写入"只留最后一条"缺陷) |
| 9 | opencode V2 compaction 源码精读(notes/12) | SRS v0.6 + ADR-004 落地 | AutoCompactor(边界/序列化/LLM 总结/失败跳过)+ Session 压缩点 + 摘要前置 system + /compact + AgentLoop 触发集成 |
| 10 | 官方 Settings 文档 + 权限口径(notes/13) | SRS v0.7 + ADR-003 落地 | SettingsManager(分层合并/永久写入)+ 会话记忆 + 四档决策 + 工具内 ask(Read 越界动态询问)+ resume 权限修复 |
| 11 | 官方 Model config 文档(notes/14) | SRS v0.8 | --model/-m 旗标 + /model 会话内切换 + session_meta 落盘/resume 恢复模型 |
| 12 | MCP 协议 spec 2025-03-26(notes/15) | SRS v0.9 + ADR-006 | MCP client(Transport/JsonRpc/McpClient/McpTool + .mcp.json 配置 + Cli 接线)+ 真实 stdio 集成测试 |
| 13 | block-TUI/brick/terminui 区块设计(notes/16) | SRS v0.10 | tui/Tui 零依赖 ANSI 渲染(区块头/分隔线/状态行/工具行)+ stripAnsi 清洗 + JCC_ANSI 降级 + Cli 接入 |
| 14 | GraalVM native-image 文档(notes/17) | SRS v0.11 + ADR-007 | pom native profile(--no-fallback/URL 协议/堆栈) + 反射元数据目录 + 守护测试 |
| 15(规划) | JLine3/Lanterna 选型 + loop 接缝审计(notes/18) | SRS v0.12 + ADR-008 | 无代码:全屏 TUI 方案/SP2 拆解/线程模型/降级矩阵 |
| 16 | —(按 ADR-008 实现) | SRS v0.13 | 全屏 TUI SP2a:Keys/UiState/Layout(diff)/Fullscreen + jline-terminal + Cli 双轨 |
| 17 | —(SP2b) | SRS v0.14 | 工具面板(Tab 折叠)+ Home/End/←→ 键位 + 权限协作式弹窗(y/s/p/n) + 面板数据 |
| 18 | —(SP2c) | SRS v0.15 | 主题(Palette default/plain + /theme)+ 斜杠命令提示 + Ctrl+U 清行 + 空态占位 |
| 19 | —(原生构建验证) | SRS v0.16 | GraalVM 21.0.12 接入 + 插件 0.11.1 + 构建链路打通(native-image 实跑成功到链接步,缺 MSVC) |

详见 [docs/工程记录-迭代过程.md](docs/工程记录-迭代过程.md)。

## 路线图

- **v0.2(完成)**:✅ --resume ✅ token 估算分级 ✅ 自动压缩 ✅ /compact ✅ 权限规则文件 ✅ 工具内 ask ✅ --model//model(含 resume 恢复模型)
- **v0.3(收尾)**:✅ MCP client ✅ 区块式 UI v0.1 ✅ GraalVM 打包配置
- **v0.4(进行中)**:✅ SP2a ✅ SP2b ✅ SP2c ✅ GraalVM 原生构建链路打通(Windows 需装 VS2022 Build Tools 出 jcc.exe);后续:其它打磨/新特性
- **v0.3+**:MCP client、区块式 TUI、GraalVM 打包

## 许可

遵循原仓库模板许可;详见各文件头部与仓库设置。
