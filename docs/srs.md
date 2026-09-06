# jClaudeCode 软件需求规格说明书(SRS)

> 版本:v0.2(决策已收敛)· 2026-09-06
> 状态:定稿候选 —— 关键决策已由用户拍板(§2.2/§2.3/§3.2/§3.5);剩余小项见 §8,确认后升 v1.0。
> 输入依据:docs/notes/01-03、docs/PLAN.md、用户已确认定位:**工具型**。

## 1. 引言

### 1.1 目的
定义 jClaudeCode —— 用 Java 实现的"终端 AI 编程助手" —— v0.1 的需求基线。
本文档是开发、评审与验收的**唯一需求依据**;先于设计(ADR)与编码。

### 1.2 范围
v0.1 = 第一个可用闭环(能真实完成小任务)。非目标见 §6。

### 1.3 术语
- **Agent loop**:输入 → 模型(带工具定义)→ 文本/tool_use → 宿主执行工具 → tool_result 回填 → 循环,直到模型输出无工具调用的回复(end_turn)。
- **Turn**:loop 中一次"模型输出 → 工具执行 → 结果回填"往返。
- **工具 (Tool)**:模型可请求执行的本地能力(Bash/Read/Edit/Write/Glob/Grep),宿主侧 Java 实现。
- **Provider**:模型供应商适配层(Anthropic / OpenAI 兼容…),把统一请求转成各家协议。
- **压缩 (Compaction)**:上下文接近上限时把旧对话压成摘要(v0.2 实现,v0.1 仅预留)。
- **会话 (Session)**:一次对话的内存消息 + JSONL 转写文件。

## 2. 总体描述

### 2.1 产品定位
终端里运行、面向本地代码仓库的 AI 编程助手:能读项目、精确改文件、跑命令与测试,以多轮自主循环完成开发任务;对标 Claude Code 的核心闭环,独立实现、非复刻品。

### 2.2 目标用户与主场景 ✅(已确认)
**个人开发者日常使用为主**:在本地仓库修 bug、加功能、跑测试,权限询问式交互。
同时为 CI/脚本 **headless 预留接口**:非交互模式(见 FR-33),v0.1 不承诺完整 headless 体验。

### 2.3 运行环境 ✅(已确认)
- **Windows / Linux / macOS 三平台为一等公民**;纯 JDK 21+,不依赖平台专属特性。
- shell 差异(Windows cmd/powershell vs POSIX sh)在设计中抽象,不在需求里偏袒某平台。
- API 依赖:模型供应商 API(用户自带 key,§5);本机网络连通性见 §8-③。

### 2.4 使用方式
交互式 CLI(默认)+ 预留非交互 headless(-p,FR-33)。交互形态参考:Claude Code / opencode 的命令行会话:输入 → 模型流式输出 → 工具执行可见 → 权限询问 → 循环至完成。

## 3. 功能需求(FR)
优先级:P0 = v0.1 必做;P1 = v0.2 起;P2 = 远期。依据 = 学习笔记,防止拍脑袋。

### 3.1 会话与 Agent loop(核心)
| 编号 | 优先级 | 需求 | 依据 |
|---|---|---|---|
| FR-01 | P0 | 输入→(系统提示+历史+工具定义)→流式调用→文本实时显示→tool_use→执行→tool_result 回填→循环;end_turn 结束 | notes/01 §1 |
| FR-02 | P0 | 当前轮可中断(Ctrl+C),安全回到输入态;正在执行的进程被终止 | notes/01 |
| FR-03 | P0 | `max_turns` 上限(可配,默认值设计中定),达到后提示并可继续/退出,防失控 | notes/01 §1 |
| FR-04 | P0 | 每条消息以 API 形态**先持久化**到 JSONL(崩溃可恢复):`~/.jcc/projects/<项目>/<会话>.jsonl` | notes/01 §7、notes/02 §A |
| FR-05 | P1 | `--resume` 恢复历史会话 | notes/01 §7 |
| FR-06 | P0 | 内置默认系统提示词(角色、工具纪律、输出要求);`--system` 可覆盖【文案定稿见 §8-①】 | notes/02 §D |
| FR-07 | P1 | 粗 token 估算(4/3 padding)+接近上限提示;完整压缩 v0.2 | notes/02 §B/C |
| FR-08 | P0 | 模型/网络/解析错误 → 可读错误并回到输入态,不崩溃 | NFR-4 |

### 3.2 工具 ✅(已确认:四类全部 P0)
| 编号 | 优先级 | 需求 | 依据 |
|---|---|---|---|
| FR-10 | P0 | **Bash**:项目 cwd 执行命令;返回 stdout/stderr/退出码;默认超时与最大输出限制(超长截断并显式标记);支持后台任务(P1) | notes/02 §D Bash 契约 |
| FR-11 | P0 | **Read**:读文件(带行号/偏移)、列目录;单文件过大给截断提示 | notes/01 §3 |
| FR-12 | P0 | **Edit**:精确补丁(`old_string` 唯一、`replace_all`、`new_string≠old_string`);read-before-write + mtime 过期校验 | notes/02 §D Edit 契约 |
| FR-13 | P0 | **Write**:新建/覆盖文件(与 Edit 共享 mtime 校验思路) | notes/02 §D |
| FR-14 | P0 | **Glob/Grep**:按模式找文件、按正则搜内容 | notes/01 §3 |
| FR-15 | P0 | 工具 schema 由 Java 定义自动生成 JSON Schema;携带能力标记(只读/破坏性),供权限与(未来)并行调度 | notes/02 §D |
| FR-16 | P1 | 只读工具并行、写工具串行(v0.1 全串行,标记先行) | notes/01 §5 |
| FR-17 | P0 | 工具执行输出超限/超大文件:截断或落盘给路径,不硬塞上下文 | notes/02 §A/D |

### 3.3 权限与安全
| 编号 | 优先级 | 需求 | 依据 |
|---|---|---|---|
| FR-20 | P0 | 默认:只读工具自动放行;写文件与命令逐条询问;询问支持"本次会话记住";`--dangerously-skip-permissions` 全放行(显著警告) | notes/01 §4/§7 |
| FR-21 | P0 | 工具被拒 → 以 `is_error` tool_result 回给模型,模型应变通 | notes/02 §D |
| FR-22 | P0 | 跨出启动目录(cwd)的文件操作需额外确认(目录逃逸防护) | notes/02 §D |
| FR-23 | P2 | 命令级规则(如 `Bash(npm *)`)、设置分层(项目/全局) | notes/01 §4 |

> §3.3 口径补充(官方 docs 回填,详见 notes/04):只读放行分两层 —— 工具级只读(Read/Grep/Glob)+ **命令级内置只读清单**(ls/cat/head/grep/… 免问);目录(工作目录及附加目录)外读取一律要问。批准持久化分层:命令类批准可存项目级设置文件(持久),**文件修改类批准仅本会话有效**。规则语法 `Tool(specifier)` 与 `*` 通配用于 FR-23 的 v0.1 简化版(仅前缀精确匹配,复合命令/通配陷阱进 ADR,不全量实现)。

### 3.4 界面(CLI)
| 编号 | 优先级 | 需求 |
|---|---|---|
| FR-30 | P0 | 会话视图:文本流式显示;工具调用"正在执行…";结果截断显示;权限询问用可选项(允许/拒绝/本次会话都允许) |
| FR-31 | P1 | 斜杠命令最小集:`/model`、`/exit`(压缩/resume 随功能跟进) |
| FR-32 | P2 | 区块式 TUI(主面板+工具面板+输入行) |
| FR-33 | P1 | **headless 预留**:`-p "<prompt>"` 非交互单次执行;输出含最终文本/工具摘要/退出码;v0.1 定义接口与 JSON 结构,不承诺全功能 | —— |

### 3.5 模型接入 ✅(已确认:立刻做多 provider 抽象)
| 编号 | 优先级 | 需求 |
|---|---|---|
| FR-40 | P0 | **Provider 抽象层**:统一请求/消息/工具格式;v0.1 实现两个适配器:① Anthropic Messages API(流式)② OpenAI 兼容 API(chat completions,能接 deepseek/本地 Ollama 等);模型差异(如 tool 调用协议)由适配器抹平 |
| FR-41 | P0 | Provider 选择:配置/环境变量(默认 Anthropic);模型可切换(env/`--model`) |
| FR-42 | P0 | key 管理:每 provider 从对应环境变量读取(如 ANTHROPIC_API_KEY / OPENAI_API_KEY),绝不明文入库 |
| FR-43 | P1 | 流式差异兜底:不支持流式的端走非流式;OpenAI 工具调用格式转统一内部格式 |

### 3.6 headless(预留,见 FR-33)
- v0.1 仅需:识别 `-p` 参数、跑一轮 loop、打印结构化结果、按成功/失败/超限退出,退出码可被 CI 消费。
- 详细 JSON 契约与权限模式(P2 白名单)进 v0.2。

## 4. 非功能需求(NFR)
- **NFR-1 平台**:JDK 21+;Windows/Linux/macOS 一等公民;shell 差异抽象;验收须在三平台(或至少 Windows+Linux)冒烟。
- **NFR-2 性能**:冷启动 ≤ 5s(jar 直启,不引重量级框架);流式首字延迟 ≤ 3s(网络正常时)。
- **NFR-3 安全**:API key 仅环境变量,不进仓库/日志/会话文件/终端回显;`--dangerously-skip-permissions` 醒目警告。
- **NFR-4 可靠性**:错误全部可读化并回到输入态;SSE/SSE 等价流坏帧容错;先持久化后进下一轮;中断不留半写状态。
- **NFR-5 数据**:会话仅存 `~/.jcc/`(gitignore);零遥测。
- **NFR-6 可维护**:包分层 model/session/llm(provider)/tool/loop/cli,依赖单向;关键机制配 ADR。
- **NFR-7 依赖最小**:jackson-databind + jline3(+junit);不引框架。
- **NFR-8 语言**:v0.1 UI 中文输出(与开发者一致)【可改】。

## 5. 外部接口
- **模型 API(v0.1 两个适配器)**:
  - Anthropic:`POST https://api.anthropic.com/v1/messages`(stream);`ANTHROPIC_API_KEY`;默认模型 `claude-sonnet-4-6`(env `ANTHROPIC_MODEL`)。
  - OpenAI 兼容:`POST {baseURL}/chat/completions`(stream);`OPENAI_API_KEY` + `OPENAI_BASE_URL` + `OPENAI_MODEL`。
- **文件系统**:工具默认活动于启动目录;目录外读写需确认(FR-22)。
- **进程**:命令经 JDK ProcessBuilder。

## 6. 范围与非目标(v0.1 明确不做)
- MCP、hooks/plugins、子代理、plan mode、skills、区块式 TUI(v0.1);
- 压缩的实际实现(v0.2,本版留 token 估算与数据模型);
- 遥测/云同步、IDE/GUI 集成;
- 完整 headless 体验(v0.1 仅接口预留);
- 不 1:1 复刻 Claude Code UI/文案。

## 7. 验收标准(DoD)
- **A1**:真实小仓库任务("修个 bug 并跑通测试")自主完成闭环(允许人工确认权限)—— 需用到 Bash+Read+Edit(+Grep)四个工具的真实协作。
- **A2**:Ctrl+C、权限拒绝、网络错误三条路径符合 FR-02/21/08 与 NFR-4:不崩溃、不丢消息。
- **A3**:会话 JSONL 正确落盘,逐行 = API 形态消息,人工可校验。
- **A4**:`mvn test` 通过;冷启动 ≤ 5s;Windows+Linux 冒烟通过。
- **A5**:文档齐备:SRS(本文档)+ ADR + README(真实使用说明)。
- **A6**:切到 OpenAI 兼容 provider(如本地 Ollama)能跑通同一最小任务(验证 FR-40 抽象真的可用)。

## 8. 开放问题(定稿前的小项)
- ① **FR-06 系统提示词**:默认文案由谁定稿?(建议:先出一版中文草案放 ADR-002,用户可改 —— 待确认)
- ② **NFR-8**:UI 中文输出,确认?(默认中文)
- ③ **网络实测**:本机到 api.anthropic.com / 各家端点连通性,需在开发环境实测一次(可配代理/镜像)
- ④ **headless JSON 结构**(FR-33)细节进设计期,不阻塞 SRS 定稿
