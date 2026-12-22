# 41 环境变量完整清单(round 40 计划)

> **状态标注(2026-11-14 第 4 批)**:本表是 **2026-09-07 的历史快照**,当时只有 12 个变量;
> 当前源码实读约 **40 个 `JCC_*` + 6 个 `ANTHROPIC_*/OPENAI_*` + NO_COLOR/代理兼容变量**。
> **不要再当"完整清单"使用**;当前权威口径见 [OPEN-ITEMS.md](../OPEN-ITEMS.md) §2.9/§2.10,
> 以及 `README.md` 环境变量表(待与源码同步)。下表原样保留以追溯当时的扫描结果。

扫描结果(2026-09-07):grep src/main/java/ 找到 12 个 env var

| 变量 | 位置 | 说明 | 默认值 |
|---|---|---|---|
| ANTHROPIC_API_KEY | AnthropicProvider | API 密钥 | 无(必填) |
| ANTHROPIC_MODEL | AnthropicProvider | 模型名 | claude-sonnet-4-6 |
| OPENAI_API_KEY | OpenAICompatProvider | API 密钥 | 无(必填) |
| OPENAI_BASE_URL | OpenAICompatProvider | 端点地址 | https://api.openai.com/v1 |
| OPENAI_MODEL | OpenAICompatProvider | 模型名 | gpt-4o-mini |
| JCC_PROVIDER | Providers | 供应商选择 | anthropic |
| JCC_TUI | Cli / Tui | 全屏 TUI 开关 | 1(开) |
| JCC_ANSI | Cli / Tui | ANSI 颜色开关 | 1(开) |
| JCC_THEME | Tui / Palette | 主题名称 | default(可选 plain;monokai 非合法值) |
| JCC_MCP_GET_STREAM | HttpTransport | MCP GET 下行流 | 1(开) |
| JCC_BASH_DEFAULT_TIMEOUT_MS | BashTool | Bash 默认超时 | 120000 |
| JCC_BASH_MAX_TIMEOUT_MS | BashTool | Bash 超时上限 | 600000 |
| NO_COLOR | Tui | 标准无色(跨工具约定) | -- |

BashTool 的 timeout 变量通过 BashTool.envLong() 读取,不在 grep 中直接出现 getenv()。

## 当前权威清单

> **本表是当前唯一权威口径**(2026-11-15 第 5 批 A 路建立)。上方的历史快照仅作追溯;
> 本表变量集合以 `src/main/java` 源码实扫为准,并由
> `src/test/java/dev/jclaudecode/cli/EnvVarDocDisciplineTest.java` 做双向纪律校验
> (源码有本表无 / 本表有源码无,都会红)。`README.md` / `USAGE.md` / `.env.example`
> 只列常用项速查,**不再自称完整**;如有出入一律以本表为准。

共 **59** 个条目:

- 本工具自有键 **48** 个:`JCC_*` 42 个 + `ANTHROPIC_*` / `OPENAI_*` 6 个;
- 标准/兼容变量 **7** 个:`NO_COLOR` 1 个 + 代理兼容名 6 个
  (`HTTPS_PROXY` / `https_proxy` / `HTTP_PROXY` / `http_proxy` / `NO_PROXY` / `no_proxy`);
- shell 脚本变量 **4** 个(`JCC_SKIP_PREPUSH` / `JCC_PREPUSH_REF` / `JCC_CHECK_TAG` /
  `JCC_MVN_CMD`),由 `scripts/*.sh` 读取,不在 `src/main/java`。

其中被纪律测试纳入双向比对的源码键为 **55** 个(48 + 7);4 个 shell 变量在
`EnvVarDocDisciplineTest.EXEMPT` 登记豁免。读取位置相对
`src/main/java/dev/jclaudecode/`(shell 脚本变量相对仓库根)。

| 变量 | 读取位置 file:line | 说明 | 默认值 |
|---|---|---|---|
| `ANTHROPIC_API_KEY` | llm/AnthropicProvider.java:174 | Anthropic API 密钥 | 无(必填) |
| `ANTHROPIC_BASE_URL` | llm/AnthropicProvider.java:182 | Anthropic 自定义端点(中转/代理网关) | 官方 https://api.anthropic.com/v1/messages |
| `ANTHROPIC_MODEL` | llm/AnthropicProvider.java:179 | Anthropic 模型名(`--model` 可覆盖) | claude-sonnet-4-6 |
| `HTTPS_PROXY` | net/ProxySettings.java:47 | HTTPS 代理(标准大写兼容名) | 未设置(回落 JVM 默认) |
| `HTTP_PROXY` | net/ProxySettings.java:48 | HTTP 代理(标准大写兼容名) | 未设置(回落 JVM 默认) |
| `JCC_ANSI` | tui/Tui.java:139 | ANSI 颜色开关(0 / false 禁用) | 1(开) |
| `JCC_ANTHROPIC_THINKING` | llm/ModelDialect.java:104 | 强制开/关 Anthropic 扩展思考(1 开 / 0 关) | 未设置(按模型名判断) |
| `JCC_API_CONNECT_TIMEOUT_MS` | net/Timeouts.java:62 | LLM 建连超时 | 30000 |
| `JCC_API_IDLE_TIMEOUT_MS` | net/Timeouts.java:156 | 流内最长无数据时间(SSE、网页抓取、MCP HTTP POST 与 OAuth/模型列表响应体共用;0 = 关看门狗) | 120000 |
| `JCC_API_RESPONSE_TIMEOUT_MS` | net/Timeouts.java:71 | LLM 等响应头超时 | 600000 |
| `JCC_AUDIT` | tool/PermissionGate.java:536 | 权限审计日志开关(0 = 关) | 开(默认记录) |
| `JCC_AUDIT_GZIP` | tool/PermissionGate.java:630 | 审计日志轮转 gzip 压缩(1 = 开) | 关 |
| `JCC_AUTO_COMPACT_BUFFER` | loop/AgentLoop.java:362 | 压缩安全垫 token | 20000 |
| `JCC_BASH_DEFAULT_TIMEOUT_MS` | tool/BashTool.java:37 | Bash 默认超时 | 120000 |
| `JCC_BASH_MAX_TIMEOUT_MS` | tool/BashTool.java:42 | Bash 超时上限(小于默认值时以默认值为准) | 600000 |
| `JCC_CHECKPOINT_KEEP` | tool/Checkpoints.java:53 | 检查点留存数(非法/非正回退默认) | 20 |
| `JCC_CHECK_TAG` | scripts/pre-push-check.sh:44 | pre-push 门禁日志标签(shell 脚本变量) | pre-push |
| `JCC_COMPACT_KEEP_TOKENS` | loop/AgentLoop.java:363 | 压缩保留尾段预算 token | 8000 |
| `JCC_COMPACT_SUMMARY_TOKENS` | loop/AgentLoop.java:364 | LLM 总结输出上限 token | 4096 |
| `JCC_CONTEXT_LIMIT` | loop/AgentLoop.java:361 | 上下文上限 token | 200000 |
| `JCC_GOAL_VALIDATE_CMD` | cli/Cli.java:1048 | goal 模式客观验证命令(用户显式配置,模型不可注入) | 未设置(noop 验证器) |
| `JCC_HOME` | JccPaths.java:60 | 配置与数据根(回落系统属性 user.home) | user.home |
| `JCC_HOOK_TIMEOUT_MS` | tool/Hooks.java:80 | 单条生命周期 hook 超时(非法/非正回退默认) | 10000 |
| `JCC_HTTPS_PROXY` | net/ProxySettings.java | HTTPS 出网代理(JCC 自有名,优先于标准名) | 未设置(该 scheme 回落 JVM 默认) |
| `JCC_HTTP_PROXY` | net/ProxySettings.java | HTTP 出网代理(JCC 自有名,优先于标准名) | 未设置(该 scheme 回落 JVM 默认) |
| `JCC_HTTP_TOKEN` | cli/Cli.java:381 | Headless HTTP 服务鉴权 token | 未设置(不鉴权) |
| `JCC_MAX_BUDGET_USD` | llm/UsageTracker.java:82 | 本会话成本上限(超限退出码 4) | 未设置(不限制) |
| `JCC_MAX_DIRECT_TOOLS` | loop/AgentLoop.java:1408 | 工具直发上限(超出仅发核心工具 + ToolSearch) | 50 |
| `JCC_MCP_GET_STREAM` | mcp/HttpTransport.java:222 | MCP GET 下行流(0 = 关,纯 POST) | 1(开) |
| `JCC_MCP_PASS_ENV` | mcp/StdioTransport.java:66 | MCP 子进程显式放行的机密变量名(逗号分隔) | 未设置(全部剥除) |
| `JCC_MCP_STDIO_TIMEOUT_MS` | net/Timeouts.java:127 | MCP stdio 读一行超时(0 = 不限) | 120000 |
| `JCC_MODEL` | llm/Providers.java:48 | 中立默认模型名(优先于各家 `*_MODEL`,`--model` 再覆盖) | 各家内置默认 |
| `JCC_MVN_CMD` | scripts/pre-push-check.sh:103 | pre-push 门禁 Maven 命令(shell 脚本变量) | 自动探测 |
| `JCC_NO_PROXY` | net/ProxySettings.java | 代理白名单(JCC 自有名;命中恒直连,先于 JVM 默认回落) | 未设置 |
| `JCC_OPENAI_INCLUDE_USAGE` | llm/OpenAICompatProvider.java:355 | 流式 usage 上报(自建网关设 1) | 仅官方端点开 |
| `JCC_OPENAI_TOKEN_FIELD` | llm/ModelDialect.java:70 | 强制输出上限字段名(方言逃生口) | 按模型自动判定 |
| `JCC_PRICE_INPUT_PER_MTOK` | llm/UsageTracker.java:80 | 输入单价(美元/百万 token) | 未设置(不报金额) |
| `JCC_PRICE_OUTPUT_PER_MTOK` | llm/UsageTracker.java:81 | 输出单价(美元/百万 token) | 未设置(不报金额) |
| `JCC_PREPUSH_REF` | scripts/pre-push-check.sh:52 | pre-push 校验的 git ref(shell 脚本变量) | HEAD |
| `JCC_PROMPT_CACHE` | llm/AnthropicProvider.java:142 | Anthropic 提示词缓存断点(1 = 开) | 关 |
| `JCC_PROVIDER` | llm/Providers.java:41 | 供应商选择(anthropic / openai) | anthropic |
| `JCC_REASONING_EFFORT` | llm/ModelDialect.java:142 | 推理强度 minimal / low / medium / high | 未设置(不发送) |
| `JCC_SESSION_MAX_LINES` | cli/Cli.java:1060 | 会话记录数阈值(触发压缩提示) | 500 |
| `JCC_SESSION_OLD_DAYS` | cli/Cli.java:1721 | 旧会话天数阈值 | 30 |
| `JCC_SKIP_PREPUSH` | scripts/pre-push-check.sh:47 | pre-push 门禁逃生口(shell 脚本变量) | 0(不跳过) |
| `JCC_THEME` | tui/Palette.java:62 | TUI 主题(plain / default) | default |
| `JCC_TRUST_PROJECT_HOOKS` | tool/SettingsManager.java:144 | 非交互信任项目 hooks(1 = 信任) | 未设置(不信任) |
| `JCC_TRUST_PROJECT_MCP` | mcp/McpConfig.java:89 | 非交互信任项目 MCP(1 = 信任) | 未设置(不信任) |
| `JCC_TRUST_PROJECT_PROMPTS` | tool/ProjectTrust.java | 非交互信任项目提示词(JCC.md/skills/commands/agents/systemAppend，1 = 信任) | 未设置(不信任) |
| `JCC_TUI` | tui/Fullscreen.java:232 | 全屏 TUI 开关(0 / false 回退区块) | 1(开) |
| `JCC_WEBFETCH_ALLOW_PRIVATE` | tool/WebFetchTool.java:238 | 允许 WebFetch 抓环回/私网(1 = 允许) | 关(拒绝) |
| `JCC_WEBSEARCH_BASE_URL` | tool/WebSearchTool.java:113 | WebSearch 自建端点(如自建 SearXNG) | https://html.duckduckgo.com/html/?q= |
| `NO_COLOR` | tui/Tui.java:143 | 标准无色变量(跨工具约定) | 未设置(有色) |
| `NO_PROXY` | net/ProxySettings.java:49 | 代理白名单(标准大写兼容名) | 未设置 |
| `OPENAI_API_KEY` | llm/OpenAICompatProvider.java:123 | OpenAI 兼容端点密钥 | 无(必填,provider=openai) |
| `OPENAI_BASE_URL` | llm/OpenAICompatProvider.java:131 | OpenAI 兼容端点 URL | https://api.openai.com/v1 |
| `OPENAI_MODEL` | llm/OpenAICompatProvider.java:129 | OpenAI 模型名(`--model` 可覆盖) | gpt-4o-mini |
| `http_proxy` | net/ProxySettings.java:48 | HTTP 代理(标准小写兼容名) | 未设置(回落 JVM 默认) |
| `https_proxy` | net/ProxySettings.java:47 | HTTPS 代理(标准小写兼容名) | 未设置(回落 JVM 默认) |
| `no_proxy` | net/ProxySettings.java:49 | 代理白名单(标准小写兼容名) | 未设置 |

### 归属说明

- 无参 `System.getenv()` 返回整表,不产生具体键 —— `ProxySettings.fromEnvMap`、
  `Hooks.readTimeout`、`AnthropicProvider.promptCacheEnabled`、
  `ModelDialect.usesMaxCompletionTokens`、`UsageTracker` 构造器与
  `McpProcessEnv.childEnvironment` 都只接整表入参;仅注释里出现的名字不收录。
- 系统/JVM 标准变量(`user.home` / `HOME` / `PATH` / `TEMP` 等)由运行环境提供:
  `JccPaths.home()` 用 `user.home` 作 `JCC_HOME` 回落,MCP 子进程继承 `PATH` / `HOME` / `TEMP`
  (环境变量净化只剥机密,不改用白名单)。它们不是本工具定义的键,故不入表。
- `McpProcessEnv.SECRET_MARKERS` 里的 `API_KEY` / `TOKEN` / `SECRET` 等是**机密名片段**
  (用于按子串匹配剥除),不是具体环境变量键,不入表。
- 4 个 `JCC_*` shell 脚本变量由 `scripts/pre-push-check.sh` / `scripts/pitest.sh` 读取,
  归入本表以便单一来源,但在 `EnvVarDocDisciplineTest.EXEMPT` 登记豁免源码比对。
- 上方历史快照段(2026-09-07,12 个变量)保留不删,仅作追溯,不参与纪律比对。
