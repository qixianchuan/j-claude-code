package dev.jclaudecode.cli;

import java.io.PrintStream;

/**
 * `jcc --help` / REPL `/help` 的完整帮助文本（§2.8 拆分：从 {@link Cli} 抽出）。
 *
 * <p>纯文本输出，不含状态；{@link Cli#help(PrintStream)} 保留为同签名委托，
 * 启动参数 {@code --help} 与 REPL {@code /help} 共用同一份内容。
 */
final class CliHelp {

    private CliHelp() {
    }

    static void print(PrintStream out) {
        out.println("jClaudeCode " + Cli.version() + " —— 终端 AI 编程助手(Java)");
        out.println();
        out.println("亮点:全屏 TUI · MCP 动态工具+信任门 · hooks 六事件 · WebSearch/WebFetch · /goal /sessions /tasks · 无头三协议+--serve");
        out.println("           · BashTool 耗时显示 · Session 路径可读 · 空工具调用可用列表提示");
        out.println();
        out.println("用法:");
        out.println("  jcc                    交互模式(写文件/命令会先询问)");
        out.println("  jcc -p \"<任务描述>\"      headless 单次执行(输出 JSON,供 CI 使用;写操作默认拒绝)");
        out.println("  jcc -p \"<任务>\" --output-format text|json|stream-json");
        out.println("                         无头输出格式(text 纯文本 / json 单行结果(默认) / stream-json 逐行事件流)");
        out.println("  jcc --continue         继续当前项目最近一次会话(等价于自动解析 id 的 --resume)");
        out.println("  jcc -p \"<任务>\" --json-schema <文件|内联JSON>   要求模型只输出符合该 Schema 的 JSON(不合规退出码 5)");
        out.println("  jcc --dangerously-skip-permissions   跳过权限确认(危险!)");
        out.println("  jcc --resume <id|path>  恢复已有会话(交互模式继续对话,沿用原会话模型)");
        out.println("  jcc --model <name>     指定模型(如 claude-sonnet-4-6 / gpt-4o-mini)");
        out.println("  jcc --version          显示版本号");
        out.println("  jcc --plan             启动即进入 plan 模式(只读探索,不修改文件)");
        out.println("  jcc --system-prompt <file>  用文件内容覆盖内置默认系统提示词");
        out.println();
        out.println("交互内斜杠命令:");
        out.println("  /exit 退出(别名 /quit)    /model [模型名] 查看/切换模型");
        out.println("  /compact 手动压缩上下文(摘要+token统计,防溢出上下文窗口)");
        out.println("  /clear   清空会话上下文并重置转写文件(不可逆,压缩点丢弃)");
        out.println("  /rewind [N] 回退最近 N 轮用户输入及其全部产物(默认 1,不可逆)");
        out.println("  /restore [编号] 文件检查点回滚(无参列出;Edit/Write 前自动快照,与 /rewind 正交)");
        out.println("  /diff [路径]  本会话改了哪些文件/改成什么样(基线=该文件最早的检查点快照;只读)");
        out.println("  /todo    查看任务清单(维护由模型经 Todo 工具负责)");
        out.println("  /tasks   查看后台 Bash 任务(状态与日志路径)");
        out.println("  /sessions [rename|rm|find] 会话管理(列表/改名/软删/按内容搜索)");
        out.println("  /cleanup [apply] 会话目录垃圾清理(默认只读报告;apply 才真删空壳目录)");
        out.println("  /export [文件名]  会话导出为 Markdown(默认 jcc-export-<会话id>.md)");
        out.println("  /effort [级别]    会话内调推理强度 minimal|low|medium|high(OpenAI o 系/gpt-5);off 清除;无参查看");
        out.println("  输入里的 @路径 会展开为文件引用块(存在才展开;超 2000 字符截断并指路 Read)");
        out.println("  /models [模型名] 从端点拉取可用模型列表/切换(等效 /model)");
        out.println("  /goal <条件> 开启持续执行(迭代上限内反复推进);/goal status|pause|resume|stop 控制");
        out.println("  /status  状态一览(provider/model、权限模式、会话、上下文占用)");
        out.println("  /doctor  环境自检(配置根/模型来源/密钥掩码/设置与 hooks 各层/扩展清单/MCP/会话);/doctor net 追加端点连通性");
        out.println("  输入里的 @shot.png 或 @img:路径 会作为图片附件发给模型(白名单 png/jpg/jpeg/gif/webp,单张≤5MB,单条≤4张)");
        out.println("  /usage   本会话用量与成本(实测/估算分列;成本需配 JCC_PRICE_*_PER_MTOK;--detail [all] 逐调用记录 / --rebuild 重建派生视图)");
        out.println("  /audit [N] [ALLOWED|ASK|DENIED] 查看权限审计日志最近条目(默认 20 条,新→旧)");
        out.println("  /mcp     MCP 连接面板(每 server 状态/清单规模/最近调用延迟/最近错误;TUI 端为精简版)");
        out.println("  /mode [模式] 查看/切换权限模式: default | acceptEdits(编辑免确认) | sandbox(只读+区内写)");
        out.println("  /history 最近输入历史(持久化在 <JCC_HOME|家目录>/.jcc/history)");
        out.println("  /trust-hooks [confirm] 预览并信任项目层 hooks(先看原文;/trust-hooks confirm 落账,下次启动生效)");
        out.println("  /trust-mcp [confirm] 预览并信任项目层 MCP 服务器(未授权的 stdio 子进程不启动;confirm 落账)");
        out.println("  /trust-prompts [confirm] 预览并信任项目层提示词(JCC.md/skills/commands/agents/systemAppend;逐文件指纹,confirm 落账)");
        out.println("  /plan 进入/退出 plan 模式(只读探索,不修改文件)");
        out.println("  /theme [plain|default] 查看/设置 TUI 主题并持久化到项目 settings.json(REPL 设置,TUI 即时生效)");
        out.println("  /init 创建项目 .jclaudecode/ 骨架(settings.json + skills/ commands/ agents/)+ .mcp.json");
        out.println("  /help 本帮助(与 --help 同源;TUI 内 /help 给多行消息区块命令索引)");
        out.println("  ToolSearch <关键词> 搜索已注册工具(按名称或描述子串匹配,大小写不敏感)");
        out.println("    示例: ToolSearch search  →  匹配名称或描述含 \"search\" 的工具");
        out.println();
        out.println("运行中插话与自定义扩展:");
        out.println("  任务运行期间直接输入文本即插话(steer),下一推理回合生效,任务结束残留转排队输入");
        out.println("  自定义命令: ~/.jclaudecode/commands/<名>.md 或 .jclaudecode/commands/<名>.md → /<名> [args] 展开");
        out.println("  自定义技能: ~/.jclaudecode/skills/<名>/SKILL.md → 清单注入系统提示词,模型按需读正文");
        out.println("  子代理: 模型经 task 工具派发只读子任务(Read/Glob/Grep/RepoMap),并行执行");
        out.println("  自定义角色: ~/.jclaudecode/agents/<名>.md 或 .jclaudecode/agents/<名>.md → task 的 subagent 参数");
        out.println("              frontmatter 写 description,正文即该角色的追加指令(只改提示词,不扩权)");
        out.println("界面:真机 tty 下默认全屏 TUI(↑↓滚动/PgUp PgDn 翻页/Ctrl+L 重绘/ESC 退出);JCC_TUI=0 或非 tty 回退区块模式");
        out.println();
        // R503 文档纠偏:此前这行照抄 shell 退出码惯例(2=shell误用/126/127/137/255),
        // 与本类 javadoc 的权威口径(2=参数错误+max_turns,4=预算,5=Schema)矛盾——
        // jcc 进程不产生 126/127/137/255,命令自己的退出码只出现在工具结果文本里
        out.println("退出码:0 成功 / 1 运行错误 / 2 参数错误或 headless 轮数用尽 / 4 超预算 / 5 Schema 不合规 / 130 中断");
        out.println();
        out.println("环境变量:");
        out.println("  ANTHROPIC_API_KEY      必填(API 密钥)");
        out.println("  OPENAI_API_KEY / OPENAI_BASE_URL / OPENAI_MODEL   OpenAI 兼容端点配置(provider=openai 时)");
        out.println("  JCC_PROVIDER           供应商选择:anthropic(默认) / openai");
        out.println("  JCC_MODEL              中立默认模型名(优先于各家 *_MODEL;--model 再覆盖它)");
        out.println("  JCC_HOME               配置/数据根(默认 user.home):<JCC_HOME>/.jclaudecode 放配置与扩展,");
        out.println("                          <JCC_HOME>/.jcc 放会话转写与输入历史");
        out.println("  JCC_CONTEXT_LIMIT      上下文上限 token(默认 200000)");
        out.println("  JCC_AUTO_COMPACT_BUFFER 压缩安全垫 token(默认 20000)");
        out.println("  JCC_TUI                界面模式:1=全屏 TUI(默认) / 0=区块 CLI");
        out.println("  JCC_ANSI               ANSI 颜色:1=启用(默认) / 0=纯文本(适配管道/日志)");
        out.println("  JCC_BASH_DEFAULT_TIMEOUT_MS   Bash 默认超时(默认 120000,上限 600000)");
        out.println("  JCC_BASH_MAX_TIMEOUT_MS       Bash 超时上限(默认 600000)");
        out.println("  JCC_MAX_DIRECT_TOOLS  工具直发上限(默认50),超出时仅发核心工具+ToolSearch按需发现");
        out.println("  JCC_HTTP_PROXY / JCC_HTTPS_PROXY / JCC_NO_PROXY   出网代理(兼容通用 http_proxy/HTTPS_PROXY/no_proxy)");
        out.println("                        形如 http://host:port;no_proxy 逗号分隔支持 主机名/.后缀/*;回环恒直连");
        out.println("  JCC_API_CONNECT_TIMEOUT_MS   建连超时(默认 30000)");
        out.println("  JCC_API_RESPONSE_TIMEOUT_MS  等响应头超时(默认 600000)");
        out.println("  JCC_API_IDLE_TIMEOUT_MS      响应流内最长无数据时间(SSE/网页抓取/MCP POST/OAuth·模型列表;默认 120000;0=关闭看门狗)");
        out.println("  JCC_MCP_STDIO_TIMEOUT_MS     MCP stdio 读一行超时(默认 120000;0=不限)");
        out.println("  JCC_PRICE_INPUT_PER_MTOK / JCC_PRICE_OUTPUT_PER_MTOK   单价(美元/百万 token),用于 /usage 与预算");
        out.println("  JCC_MAX_BUDGET_USD           本会话成本上限,超限即停(headless 退出码 4);未配则不限制");
        out.println("  JCC_OPENAI_INCLUDE_USAGE     流式 usage 上报:官方端点默认开,自建网关需设 1(=0 关闭)");
        out.println("  JCC_REASONING_EFFORT         推理强度 minimal|low|medium|high(OpenAI→reasoning_effort;Anthropic→thinking 预算)");
        out.println("  JCC_ANTHROPIC_THINKING       1=强制开 / 0=强制关 Anthropic 扩展思考(覆盖按模型名的启发式判断)");
        out.println("  JCC_PROMPT_CACHE             Anthropic 提示词缓存断点:1=开启(默认关;官方端点建议开)");
        out.println("  JCC_OPENAI_TOKEN_FIELD       强制输出上限字段名 max_tokens|max_completion_tokens(方言逃生口)");
        out.println("  退出码补充:-p 模式下 4=超 JCC_MAX_BUDGET_USD,5=--json-schema 校验不通过");
        out.println("  JCC_MCP_GET_STREAM     MCP GET 下行流:1=开启(默认) / 0=关闭(纯 POST 模式)");
        out.println("  JCC_SESSION_OLD_DAYS   旧会话天数阈值(默认30),resume 时超龄提示");
        out.println("  JCC_SESSION_MAX_LINES  会话记录数阈值(默认500),超限建议 /compact");
        out.println();
        out.println("MCP 配置:当前目录 .mcp.json,文件缺失→无 MCP");
        out.println("  格式: {\"mcpServers\":{\"github\":{\"command\":\"npx\",\"args\":[\"@modelcontextprotocol/server-github\"]}}}");
        out.println("  认证:支持 Authorization 头(如 OAuth Bearer token);HTTP 传输时构造 headers 传入即可(notes/201)");
        out.println("  401 时可触发 OAuth 授权流(自动开 localhost 回调收 code→换取 token→自动附加 Bearer,notes/174)");
        out.println("  能力:工具调用 + resources 资源读取 + prompts 提示词消费(自动发现)");
    }
}
