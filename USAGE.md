# jClaudeCode 使用文档

> 版本:v0.9.0(0.8.0 后发布后质量收口 + 斜杠命令路由单一来源与输出槽/共享 handler 抽象 + 测试/变异补强与文档分层治理;逐批明细见 [docs/README.md](docs/README.md),当前基线与未结项见 [OPEN-ITEMS.md](docs/OPEN-ITEMS.md);全量功能清单见 README 状态行)
> 更新时间:2026-12-27

## 环境要求

- **JDK**: 21+(需要虚拟线程)
- **Maven**: 3.9+(构建用;或用仓库自带 `./mvnw` 免预装)

## 构建

```bash
cd j-claude-code
./mvnw -q -DskipTests package
# 产出 target/jcc.jar (~5.3MB)
```

## 快速上手

### 1. 设置 API Key

```bash
# 方式一:Anthropic 直连
export ANTHROPIC_API_KEY=sk-ant-...
export JCC_PROVIDER=anthropic    # 可省略(默认值)

# 方式二:OpenAI 兼容端点(如 sensenova / Ollama / DeepSeek)
export OPENAI_API_KEY=sk-xxx
export OPENAI_BASE_URL=https://your-endpoint/v1
export OPENAI_MODEL=your-model-name
export JCC_PROVIDER=openai
```

### 2. 交互模式

```bash
java -jar target/jcc.jar
# 显示"你> "提示符,输入任务开始对话

# 指定模型启动(--model 覆盖环境变量 ANTHROPIC_MODEL / OPENAI_MODEL)
java -jar target/jcc.jar --model claude-sonnet-4-6
java -jar target/jcc.jar --model gpt-4o-mini
```

支持的命令:
- 直接输入任务描述,模型自动选择工具执行
- `/exit` 或 `quit` 退出(REPL 也接受 `/quit`,与 TUI 的别名一致)
- `/compact` 手动压缩上下文(早期对话压成摘要,摘要前置 system,继续对话不受影响)
- `/model` 查看当前模型;`/model <模型名>` 立即切换(会话与历史保留)
- 完整命令面(29 条主名)见 [README 斜杠命令表](README.md#斜杠命令)

### 2.1 权限询问(交互四档)

需要确认的写操作/命令会弹出选择:

```text
允许执行 Bash? [y=允许一次 / s=本次会话 / p=永久允许(写入项目设置) / n=拒绝]
```

- `y` 只放行这一次;`s` 本次会话记住(仅当前进程);`p` 永久允许(仅 Bash 命令,写入
  `<cwd>/.jclaudecode/settings.json`);`n` 拒绝(模型会收到 is_error 并换策略)。
- 文件修改(Edit/Write)不提供永久允许(官方口径:文件修改只到会话结束)。

### 3. Headless 模式(CI / 脚本)

```bash
# 简单任务(只读操作)
java -jar target/jcc.jar -p "总结这个仓库"

# 需要写操作的任务(必须加 --dangerously-skip-permissions)
java -jar target/jcc.jar -p "修改 README 标题" --dangerously-skip-permissions

# 输出 JSON 格式
# {"stopReason":"end_turn","toolTurns":3,"text":"..."}
```

> **注意**:headless 模式 `-p` 没有人可问 —— 权限策略是"一律拒绝"
> (`Approver.alwaysDeny()`),写操作以 `is_error` 回给模型,由它换策略,不会挂起等输入。
> 需要写操作时显式加 `--dangerously-skip-permissions`,或先用 `--plan` 看它想干什么。

### 4. 恢复会话

```bash
# 列出当前项目的历史会话(项目键 = 可读前缀 + 绝对路径 SHA-256 前 16 位)
ls <JCC_HOME|家目录>/.jcc/projects/<项目键>/

# 恢复指定会话(传 session ID 前缀)
java -jar target/jcc.jar --resume 21ed136d

# 或直接传 JSONL 文件路径
java -jar target/jcc.jar --resume /path/to/session.jsonl
```

恢复后进入交互模式,可继续对话;默认沿用该会话当时的模型(可用 --model 覆盖)。

### 5. 跳过权限确认

```bash
java -jar target/jcc.jar --dangerously-skip-permissions
# 所有操作自动通过,不再询问(危险!仅用于信任环境)
```

## 工具列表(14 个)

| 工具 | 功能 | 权限 |
|---|---|---|
| **Bash** | 执行 shell 命令(可后台) | 内置只读命令免问;复合命令逐段校验;其余确认 |
| **Read** | 读文件/列目录 | 自动(工作目录内);区外先询问 |
| **Edit** | 精确字符串替换(old_string 唯一) | 确认(需先 Read);越界拒绝 |
| **Write** | 新建/覆盖文件 | 确认;越界拒绝 |
| **Glob** | 按模式找文件 | 自动 |
| **Grep** | 正则搜索文件内容 | 自动 |
| **RepoMap** | 生成仓库结构图(类/方法签名) | 自动 |
| **memory** | 长期记忆读写(project/global) | 确认(读/写均需) |
| **Todo** | 任务清单三态维护(add/update/list/remove) | 确认 |
| **WebFetch** | 抓网页转纯文本(环回/内网默认拒绝) | 确认(出网) |
| **WebSearch** | 网页搜索(默认 DuckDuckGo) | 确认(出网) |
| **task** | 派发只读子代理(独立上下文) | 自动(子代理静态只读) |
| **goal** | goal 模式每轮核对退出条件 | 自动(仅状态查询/迁移) |
| **ToolSearch** | 按名称/描述检索工具 | 自动 |

`task` 在 provider 就绪后、`Todo` 在 registry 建好后、`goal` 在 goal 模式激活时按需注册;
`memory` / `ToolSearch` 由内置注册表直接提供。

## 全屏 TUI(默认)

真机真实终端(非管道)下,`java -jar target/jcc.jar` 默认进入**全屏模式**:

- 顶部 header:模型 · token · 会话 · 运行中(⏳) · goal 进度(活跃时显示 `[goal:PURSUING 3/10]`)
- 消息列表:↑↓ 逐行滚动,PgUp/PgDn 翻页,Home/End 跳顶/底
- 输入行:←→ 移光标,Enter 提交,Alt+Enter 换行,括号粘贴;**空闲时** ESC 或 Ctrl+C 退出
- 运行中:ESC 取消当前轮(已生成的部分输出保留),直接输入文本即插话(steer);
  `/goal status|pause|stop` 仍可用,其余斜杠命令等本轮结束再执行
- 工具面板:底部展示最近工具事件(黄色),**Tab 折叠/展开**
- 斜杠命令:29 条主名全部可用,`/help` 输出完整索引(由 `SlashCommands.ALL` 生成)
- 权限询问:弹出提示行"允许执行 X? [y=一次 / s=会话 / p=永久(Bash) / n=拒绝]"
- 主题:`JCC_THEME=plain` 或会话内 `/theme [default|plain]` 切换配色;Ctrl+L 强制重绘;窗口 resize 自动重建

切换/降级:

- `JCC_TUI=0` 或非 tty(管道/重定向)或 `JCC_ANSI=0` → 自动回退下方的滚动区块界面
- 全屏初始化失败会打印原因并回退,不中断使用
- 项目根 `.mcp.json` 在两种模式下都生效(stdio server 需先 `/trust-mcp` 授权)

## 区块式交互界面

交互模式下每条消息以彩色标题区块呈现(`┌─ 你` / `┌─ jClaudeCode`),工具行绿色缩进,
每轮结束打印状态行(模型 · token · 会话)。可调:

- `JCC_ANSI=0` 或设置 `NO_COLOR`:降级为纯文本(旧终端/管道环境)
- 模型输出中的 ANSI 转义序列会被自动清洗,避免破坏界面

## 构建原生二进制(GraalVM)

前置:安装 **GraalVM JDK 21**(native-image 内置)。然后:

```bash
# 构建(产出 target/jcc.exe,单文件,无 JVM 依赖)(Windows 前置:VS2022 Build Tools 的 C++ 桌面开发工作负载)
./mvnw -Pnative -DskipTests package
# 缺 VS 工具链会报 vcvarsall.bat 未找到;装好后在 VS Developer 环境同命令即成

# 冒烟
./target/jcc.exe --help
./target/jcc.exe -p "总结这个仓库"   # headless
```

- 冷启动毫秒级(对比 jar 直启 ~1s);JSON 全程 Jackson tree-model(无 POJO 反射),
  反射配置保持最小化(`src/main/resources/META-INF/native-image/dev.jclaudecode/`)
- 引入 POJO 绑定后,用 tracing agent 重新采集:见该目录 README

## MCP 外部工具

在项目根放 `.mcp.json`(生态约定格式),启动时会自动连接并把工具挂进 AgentLoop:

```json
{
  "mcpServers": {
    "filesystem": {
      "command": "npx",
      "args": ["-y", "@modelcontextprotocol/server-filesystem", "/path/to/allow"]
    }
  }
}
```

- 工具名 = `<server>_<tool>`(如 `filesystem_read_file`);调用前经权限门确认(默认询问)
- 单 server 连接失败只警告跳过,不影响会话;headless(-p)模式不连接 MCP
- 自研最小 stdio 客户端,零第三方依赖;支持 tools,server 声明 capability 时同时包装 resources/prompts

## 权限设置文件

```json
{
  "permissions": {
    "allow": ["Bash(npm run lint)", "Bash(npm run test *)"],
    "deny":  ["Read(./.env)", "Read(./.env.*)"]
  }
}
```

- 两层合并:全局 `<JCC_HOME|家目录>/.jclaudecode/settings.json` → 项目 `<cwd>/.jclaudecode/settings.json`;列表**累加**,
  **deny 优先**;破 JSON 会警告并跳过该层。旧 `.jcc/settings.json` 仍可读(双读单写),写永远落 `.jclaudecode/`。
- 交互里选 `p`(永久允许)会往项目文件追加一条 `allow` 规则。
- 读工具(Read)允许越界读取,但会先询问(工具内 ask);Edit/Write 越界一律拒绝。

## 环境变量

> **完整权威清单见 [`docs/notes/41-env清单.md`](docs/notes/41-env清单.md) 的「当前权威清单」**
> (含全部变量的读取位置 file:line 与默认值,由 `EnvVarDocDisciplineTest` 与源码双向校验);
> 本表只列常用项速查,**不再自称完整**,如有出入以权威清单为准。

| 变量 | 默认值 | 说明 |
|---|---|---|
| `ANTHROPIC_API_KEY` | (必填) | Anthropic API Key |
| `OPENAI_API_KEY` | (必填, provider=openai 时) | OpenAI 兼容端点 Key |
| `OPENAI_BASE_URL` | `https://api.openai.com/v1` | 端点地址 |
| `ANTHROPIC_BASE_URL` | 官方 `https://api.anthropic.com/v1/messages` | Anthropic 自定义端点(中转/代理网关) |
| `OPENAI_MODEL` | `gpt-4o-mini` | OpenAI 模型名(`--model` 旗标可覆盖) |
| `ANTHROPIC_MODEL` | `claude-sonnet-4-6` | Anthropic 模型名(`--model` 旗标可覆盖) |
| `JCC_PROVIDER` | `anthropic` | 供应商选择:anthropic / openai |
| `JCC_MODEL` | (各家内置默认) | 中立默认模型名(优先于各家 `*_MODEL`) |
| `JCC_HOME` | `user.home` | 配置与数据根 |
| `JCC_CONTEXT_LIMIT` | `200000` | 上下文上限 token(压缩触发阈值的基础) |
| `JCC_AUTO_COMPACT_BUFFER` | `20000` | 压缩安全垫 token(触发 = 估算 > 上限 - 安全垫) |
| `JCC_COMPACT_KEEP_TOKENS` | `8000` | 压缩保留尾段预算 token |
| `JCC_COMPACT_SUMMARY_TOKENS` | `4096` | LLM 总结输出上限 token |
| `JCC_BASH_DEFAULT_TIMEOUT_MS` | `120000` | Bash 默认超时 |
| `JCC_BASH_MAX_TIMEOUT_MS` | `600000` | Bash 超时上限 |
| `JCC_HTTP_PROXY` / `JCC_HTTPS_PROXY` | 未设置 | 出网代理(兼容 http_proxy / https_proxy / HTTP_PROXY / HTTPS_PROXY;未配置的 scheme 回落 JVM 默认代理) |
| `JCC_NO_PROXY` | 未设置 | 代理白名单(兼容 no_proxy / NO_PROXY) |
| `JCC_API_CONNECT_TIMEOUT_MS` | `30000` | LLM 建连超时 |
| `JCC_API_RESPONSE_TIMEOUT_MS` | `600000` | LLM 等响应头超时 |
| `JCC_API_IDLE_TIMEOUT_MS` | `120000` | SSE / 网页抓取 / MCP HTTP POST / OAuth·模型列表 响应体最长无数据时间(0=关看门狗) |
| `JCC_MCP_STDIO_TIMEOUT_MS` | `120000` | MCP stdio 读一行超时(0=不限) |
| `JCC_PRICE_INPUT_PER_MTOK` / `JCC_PRICE_OUTPUT_PER_MTOK` | 未设置 | 单价(美元/百万 token),用于 `/usage` 与预算 |
| `JCC_PROMPT_CACHE` | 关 | Anthropic 提示词缓存断点(1=开) |
| `JCC_HOOK_TIMEOUT_MS` | `10000` | 单条生命周期 hook 超时 |
| `JCC_MAX_BUDGET_USD` | 未设置 | 本会话成本上限(超限退出码 4) |
| `JCC_REASONING_EFFORT` | 未设置 | 推理强度 minimal / low / medium / high |
| `JCC_ANTHROPIC_THINKING` | 未设置 | 强制开/关 Anthropic 扩展思考 |
| `JCC_OPENAI_TOKEN_FIELD` | 按模型自动判定 | 强制输出上限字段名(方言逃生口) |
| `JCC_OPENAI_INCLUDE_USAGE` | 仅官方端点 | 流式 usage 上报(自建网关设 1) |
| `JCC_MAX_DIRECT_TOOLS` | `50` | 工具直发上限(超出用 ToolSearch) |
| `JCC_TUI` | `1` | TUI 模式:1=全屏 / 0=区块 |
| `JCC_ANSI` | `1` | ANSI 颜色:1=启用 / 0=禁用 |
| `JCC_THEME` | `default` | TUI 主题:plain / default |
| `NO_COLOR` | 未设置 | 标准无色变量(跨工具约定) |
| `JCC_SESSION_OLD_DAYS` | `30` | 旧会话天数阈值 |
| `JCC_SESSION_MAX_LINES` | `500` | 会话记录数阈值(触发压缩提示) |
| `JCC_MCP_GET_STREAM` | `1` | MCP GET 下行流:1=开 / 0=关 |
| `JCC_MCP_PASS_ENV` | 未设置 | MCP 子进程显式放行的机密变量名(逗号分隔) |
| `JCC_AUDIT` | 开 | 权限审计日志开关:0=关 |
| `JCC_AUDIT_GZIP` | 关 | 审计日志轮转 gzip:1=开 |
| `JCC_CHECKPOINT_KEEP` | `20` | 检查点留存数 |
| `JCC_HTTP_TOKEN` | 未设置 | `--serve` 必填；缺失或空白时退出码 2，不创建会话。`GET /health` 免鉴权，`POST /run` 需 `Authorization: Bearer <令牌>`，缺失或错误返回 401 |
| `JCC_TRUST_PROJECT_HOOKS` | 未设置 | 非交互信任项目 hooks:1=信任 |
| `JCC_TRUST_PROJECT_MCP` | 未设置 | 非交互信任项目 MCP:1=信任 |
| `JCC_TRUST_PROJECT_PROMPTS` | 未设置 | 非交互信任项目提示词(JCC.md/skills/commands/agents/systemAppend):1=信任 |
| `JCC_WEBFETCH_ALLOW_PRIVATE` | 关 | 允许 WebFetch 抓环回/私网:1=允许 |
| `JCC_WEBSEARCH_BASE_URL` | DuckDuckGo | WebSearch 自建端点 |
| `JCC_GOAL_VALIDATE_CMD` | 未设置 | goal 模式客观验证命令 |

## 会话存储

```
<JCC_HOME|家目录>/.jcc/projects/<项目键>/
├── <session-id>.jsonl   # 会话转写(NDJSON,首行 session_meta,一条消息一行)
└── ...
```

每轮用量还会以 `type=usage` 记进会话转写（resume/compact/rewind/reset 重建转写时保留并按消息锚点交织回原时序）；`/usage --rebuild` 生成的派生聚合视图按会话隔离，位于 `<JCC_HOME|家目录>/.jcc/usage/<项目键>/<会话id>.json`（系统属性 `jcc.usage.dir` 可覆盖目录）。派生文件名对非法路径字符、点前缀、超长 id 和 Windows 保留设备名使用有界前缀加原始 id 短哈希，普通 id 路径不变；明细里未知 token 显示 `?`，聚合视图单列 `unknown*` 计数。

项目键 = 可读前缀 + 绝对路径 SHA-256 前 16 位(notes/380),例 `D:/项目/甲` →
`D_____-8a3bfb34f9e9b1a1`。旧规则只做字符替换,非 ASCII 路径会落到同一目录;升级后旧目录
仍可被 `--resume` 找到,但不迁移。

## 命令的副作用等级

28 个斜杠命令里有相当一部分会改磁盘或改会话状态。按"出事后的可恢复性"分三档,
免得把只读查询和有破坏性的操作混在一起看。完整清单见 README 状态表。

| 等级 | 命令 | 说明 |
|---|---|---|
| **只读** | `/help` `/history` `/status` `/usage`(默认/`--detail`) `/todo` `/diff` `/audit` `/doctor` `/mode`(无参)`/effort` `/models` `/mcp` `/theme`(无参)`/tasks` `/sessions`(无参)`/goal status` | 不写任何状态;仅在无参时为只读 |
| **可逆 / 有备份** | `/compact` `/rewind` `/restore` `/export` `/init` `/trust-hooks` `/trust-mcp` `/trust-prompts` `/cleanup`(默认预演) `/usage --rebuild`(重建派生视图) | 会改会话或生成文件。`/compact`/`/rewind` 走 Checkpoints,可回退;`/init` 只建目录骨架。`/cleanup` **默认只预演不删** |
| **不可逆** | `/cleanup apply`(真删目录)`/clear`(清空当前会话上下文)`/goal`(设目标后会持续驱动子任务,**会烧 token**)`/theme` `/mode` `/effort` `/model` `/models <名>`(改配置落盘) | 前者删文件不可撤销;后两类不毁数据但会改行为,可能让后续每轮都按新设置跑 |

要点:

- `/cleanup` **默认只预演**(R493),真删必须显式 `apply`。
- `/trust-hooks` / `/trust-mcp` / `/trust-prompts` 都是两步制:先预览配置原文/提示词文件清单与指纹(不写台账),再 `confirm` 才写台账;`/trust-prompts` 按文件逐项授权项目 `JCC.md`(含子目录)、`skills`、`commands`、`agents` 与 `settings.json` 的 `systemAppend`(TUI 拒绝盲 confirm)。
- `/goal` 不是"设置一个值"那么简单:`GoalRunner` 是个 while 循环调度器
  (装填目标 → 校验 → 展示状态 → 再装填),会**连续多轮**推进目标,每轮都可能触发
  工具调用,**成本不受单轮预算约束**。运行中仍可用 `/goal status|pause|stop` 控制
  (REPL/TUI 同口径);pause 后可 resume,stop 丢弃当前目标(需重新下条件)。
- 非交互场景(headless)下**没有确认机会**,所有需要询问的操作要么被直接拒绝、
  要么在 `--dangerously-skip-permissions` 下全部放行。用 `--plan` 先看它想干什么。

## 已知限制

- 自动压缩:上下文超窗自动触发(先微压缩视图,仍超走 LLM 全量总结);总结失败自动跳过,不中断
- 权限规则:支持复合命令拆分校验(`&&` / `&` / `|` / `;` / 换行;引号内的连接符按数据不拆)
  与重定向检查;wrapper 剥离、参数级规则仍未实现(规划见 notes/04 §2)
- 模型别名表(opus/sonnet/haiku)未实现,直接透传给端点
- Windows 下 PowerShell 不支持 `-la` 等 POSIX 选项,请用 `ls` 或 `dir`
- sensenova 等免费端点有 429 限流,大任务可能超时
- MCP / hooks / plan mode / 多 agent 均已支持(全量功能清单见 README 状态行;用法见 README 与 docs/srs.md)
