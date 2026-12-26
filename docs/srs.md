# jClaudeCode 软件需求规格说明书(SRS)

> 版本:v0.88(推送门禁修复 R511:区分"环境没 Maven"与"测试未过",版本倒序挑 Maven、路径转 Windows 风格;第三轮审查 P3 批 R512:runGit 超时 / StdioTransport 收孙进程 / Hooks StringBuffer / AgentLoop 前置回调兜底 / GET 流置终态 / MCP-Protocol-Version 接线 · 2026-09-17)  
> **演进**:本行记录的是 R511/R512 时的版本沿革;**当前状态以下一行状态行 + `docs/OPEN-ITEMS.md` 为准**(2026-11-15 第 8 批校准)。
> 状态:v0.9.0 —— R548 + 8 批分期复审 + 专家复核 + 2026-11-27 分批回查 + 2026-12-16 第 9~25 批 + 发布后改进第 26 批 + 第 27 批斜杠命令路由单一来源 + 第 28 批测试覆盖补强 + 第 29 批定向变异测试补强 + 第 30 批 CancellableHttp 直测补齐 + 第 31 批 OAuth/MCP 资源测试洼地补齐 + 第 32 批 Providers 环境解析接缝 + 第 33 批 WebFetch 契约与边界补测 + 第 34 批 MCP 适配层补测 + 第 35 批 TUI 状态行与按键边界补测 + 第 36 批 Glob/Read 契约与边界补测 + 第 37 批 Doctor 自检契约与边界补测 + 第 38 批 BashTool 契约与流捕获边界补测 + 第 39 批 ChangeDiff 契约与边界补测 + 第 40 批 OAuthFlow 契约与边界补测 + 第 41 批文档分层治理与索引 + 第 42 批 0.9.0 版本发布 + 第 43 批斜杠命令输出槽与共享 handler + 第 44 批斜杠命令共享 handler 扩展 + 第 45 批斜杠命令共享 handler 续并 + 第 46 批 /diff 共享 handler 与 /tasks 参数边界 + 第 47 批主题与模型列表共享 handler + 第 48 批非打包环境版本回退修复 + 第 49 批 /doctor 共享 handler + 第 50 批 /plan 共享 handler + 第 51 批 /model 解析与文案共享 + 第 52 批 /goal 校验器与控制分类收口 + 第 53 批 /help 索引生成收口 + 第 54 批 Cli 拆分第一步（帮助文本外移）+ 第 55 批 serve 装配外移 + 第 56 批 CliResume 会话装配外移与 EOL 校准 + 第 57 批 CliReports 报告纯函数外移与文件数校准 + 第 58 批 信任/会话报告外移 + 第 59 批 状态/主题/历史辅助外移 + 第 60 批 MIT LICENSE 与 Gitee Go 流水线改写 + 第 61 批 PIT 分片入口与 session 分片实测 + 第 62 批 提示词内容信任边界声明 + 第 63 批 切换 Apache-2.0 许可 + 第 64 批 合入用量持久化账本 + 第 65 批 用量账本复核修正 + 第 66 批 复核补强 + 第 67 批 提示词硬信任门 + 第 68 批 账本边界与 CI 路径收口 + 第 69 批 派生视图文件名可写性收口 + 第 70 批 PIT 三包分片基线刷新 + 第 71 批 改进记录流水线迁入仓库 + 第 72 批 OAuthTrigger 覆盖补强 + 第 73 批 OAuthTrigger 满覆盖 + 第 74 批 PathSafety 定向变异补强 + 第 75 批流水线审查修正与当前指标对齐 + 第 76 批改进记录发布保护 + 第 77 批服务启动前校验 · 2926 用例(2922 通过 / 4 跳过) · 430 份笔记(编号至 450) · 版本 **0.9.0**(pom=VERSION=dist 校验链 OK,dist/jcc-0.9.0 已生成;native exe 待真实终端重建) · GraalVM 原生 jcc.exe(0.5.0 版本产物 57.4MB,热启 47-70ms)
> 能力面(含 R488:项目层 hooks 信任门 /trust-hooks + 只读判定双向加固 + 检查点恢复越界防护):REPL + 全屏 TUI 双前端(**命令面一致**,notes/380 拉平:底层能力尽量复用 Cli 静态纯函数,呈现各自适配;分派表的完全收敛仍是结构性项) · AgentLoop 自主循环 · steer 插话 · /rewind 回退 · /restore 文件检查点 · 生命周期 hooks(PreToolUse exit 2 可阻断/PostToolUse/Stop) · **配置根统一(notes/379)**:`JCC_HOME` 贯通全部根(设置/会话/历史/约定),配置与扩展在 `.jclaudecode/`、程序数据在 `.jcc/`,旧项目 `.jcc/settings.json` 双读单写兼容 · **`JCC_MODEL` 落实**(优先级 `--model` > `JCC_MODEL` > 各家 `*_MODEL`) · **会话目录键 = 可读前缀 + SHA-256 前 16 位**(notes/380,修非 ASCII 路径碰撞;旧目录只读不迁) · Todo 清单 · /export 会话导出 + @文件引用 · Bash 后台任务 + /tasks · WebFetch(HTML 粗提取) · /effort 推理强度(OpenAI 侧) · JCC.md 分层约定(全局+项目根启动注入、子目录按需) · task 子代理 · Skills/自定义命令/自定义角色 · memory · /models 模型发现 · --serve HTTP SSE · 无头三格式(--continue/--json-schema) · OAuth(PKCE+state) · MCP(stdio/HTTP,tools+resources+prompts) · HTTP 代理 · 分层超时+SSE 看门狗 · 提示词缓存(JCC_PROMPT_CACHE) · 用量/预算熔断 · 逐调用用量落盘与 `/usage --detail/--rebuild` 会话级派生账本（按消息锚点保时序、未知 token 单列）；项目提示词硬信任门（JCC.md/skills/commands/agents/systemAppend 逐文件指纹 + `/trust-prompts`） · 权限模式(acceptEdits/sandbox) · Bash 安全加固 · 内置工具 14 个(含按需注册的 task/Todo/Goal) · **/doctor 环境自检**(notes/381:模型来源/密钥掩码/配置根与旧布局/设置与 hooks 各层/扩展清单/MCP(区分声明/已授权/已连接)/会话/代理;`/doctor net` 才出网) · **项目层 MCP 信任门 `/trust-mcp`**(notes/398:`ProjectTrust` 泛化到 hooks+MCP 两类,`.mcp.json` 未授权不启动 stdio 子进程;台账记指纹而非布尔) · **MCP 子进程环境变量净化**(notes/398:`McpProcessEnv` 按变量名剥除机密,`JCC_MCP_PASS_ENV` 显式放行,告警只列变量名不列值) · **命令占位符 `$ARGUMENTS`/`$1..$9`**(notes/382:无占位符时行为逐字不变) · **UserPromptSubmit hook**(notes/382:exit 2 拒绝本次输入、stdout 作附加上下文、不参与 matcher) · **`/compact <指示>`**(notes/383:指示追加、不替换摘要模板) · **`/diff` 会话变更预览**(notes/384:基线=最早检查点快照,零依赖 LCS,与 /restore 同源反向) · **图片输入**(notes/385:内容块 `ContentBlock.Image` + 双 Provider 序列化,**只做 user 侧**——OpenAI 的 role:tool 不能带图,工具结果图片明确不做;`@shot.png` / `@img:路径` 附件,白名单+5MB+4 张闸;token 估算按固定成本避免 base64 撑爆预算) · **Anthropic thinking 预算**(notes/386:`/effort` 按方言落地,强度→budget_tokens 1k/4k/16k/32k,自动抬高 max_tokens 满足 budget<max_tokens,`JCC_ANTHROPIC_THINKING` 可强制开关)
> 质量面:外部 review P0/P1 全量核销 · 并发回归锁定(UiStateConcurrencyTest) · 触发式收官扫描 · release 双路径演练零缺口(jar+native) · **缺陷修复配反向断言**(先证明缺陷存在、再证明修复生效) · **全项目分期分批复审四面收官(R541~R544)+ 两轮收口(R545~R546)** · **四条单一出口纪律由 `SingleExitDisciplineTest` 源码扫描在 CI 拦住**(原子写/截断不拆代理对/子进程字符集/路径边界与写法归一化,详见 notes/449 与开发指南 §4.6)
> 规划:**阶段十一已收官**(notes/387:13 个编号 G63~G75 全部落地,2 项带明确范围声明/待环境;候选池按触发条件排序:worktree 隔离、statusline/output-styles、MCP server→client 响应、剪贴板图片、导出落盘图片;native exe 重建待真实终端执行 `scripts/release.sh native`)
> 历史:逐轮明细见[工程记录节奏表](工程记录-迭代过程.md)(↔notes/321~387 一一对应);本状态行为**覆盖制**(notes/361)——只反映当前态,不再追加历史段
> 依据:docs/notes/01~12、claurst spec 01/03/06、官方 docs、桌面 PDF 97页、opencode V2 compaction 源码
> 约束:文档中每个性能数字、参数名、错误路径均有学习依据可追溯

## 1. 项目定位与范围

### 1.1 产品定位
终端 AI 编程助手:在本地代码仓库里,通过 ReAct 循环自主完成"读项目→改代码→跑测试"的任务。
对标 Claude Code 的核心闭环,独立实现、非复刻品。

### 1.2 目标用户与主场景 ✅
个人开发者日常使用为主(修bug/加功能/跑测试,权限交互式);CI/脚本 headless 预留(-p)。

### 1.3 v0.1 范围
可独立运行的 MVP 闭环:双 Provider(Anthropic/OpenAI 兼容)+ 6 工具 + 权限门 + 会话 JSONL + CLI(交互 + headless)。
**不做**:MCP/hooks/plugins/skills/子agent/plan mode/区块式 TUI/GraalVM 打包/remote/遥测。

## 2. 运行环境

| 项 | 要求 |
|---|---|
| JDK | 21+(LTS),虚拟线程可用 |
| 平台 | Windows/Linux/macOS 一等公民;shell 差异抽象见 BashTool |
| 依赖 | jackson-databind(≥2.17);junit-jupiter(测试);**零框架**(NFR-7) |
| 网络 | 需访问 model API;api.anthropic.com 或用户配的 OPENAI_BASE_URL(连通性需实测) |
| 存储 | `~/.jcc/projects/<cwd-hash>/` 会话文件;磁盘 <100MB/千轮 |

## 3. 功能需求(FR)

### 3.1 会话与 Agent Loop(FR-01~08)

| FR | 优先级 | 需求(实现级) | 性能/约束 | 依据 |
|---|---|---|---|---|
| 01 | P0 | ReAct 循环:用户输入→组装(system+messages+tools)→流式调API→文本增量实时显示→tool_use→执行→tool_result回填→循环;`stop_reason=="end_turn"` 或无tool_use →结束 | max_tokens 默认8192 | notes/01 §1, PDF ch4 |
| 02 | P0 | 当前 turn 可中断(Ctrl+C):执行中的ProcessBuilder.destroyForcibly()→安全回到输入态 | 响应<200ms | notes/01 §2, PDF ch15.3 |
| 03 | P0 | `max_turns` 上限(默认30,可配);达到后不执行本轮工具,提示"已达上限",可选择继续或退出 | 工具轮次计数(不含无工具的最终轮) | notes/01 §1 |
| 04 | P0 | 每条消息以中立JSON格式追加JSONL(角色+内容块),先落盘再进下一轮API调用 | 落盘延迟<10ms(SSD) | notes/01 §7, notes/05 §2.1 |
| 05 | P1 | `--resume <session-id>` 恢复:读JSONL→重建messages→恢复FileStateCache | **v0.1+ 已实现**(读JSONL重建;FileStateCache 恢复留待) | notes/05b §22 |
| 06 | P0 | 默认系统提示词内置;`--system`覆盖;每次请求注入动态上下文{cwd,platform,date} | 见§3.6 | notes/05 §2.9, notes/05b §7 |
| 07 | P1 | token估算:序列化消息→**按码点分类折算**(ASCII 4字符≈1 token;CJK ~1.2字符≈1 token;notes/34 D1);阈值60%/80%/100%分级提示;**v0.2 叠加自动压缩触发** | **已实现**(TokenEstimator + 交互模式显示 + AgentLoop 每轮触发;round 32 修 CJK 低估) | notes/05 §2.2, notes/12 §1.6, notes/34 |
| 08 | P0 | 模型/网络/解析错误→可读错误文本→回到输入态;prompt过长→触发压缩/重试路径 | **自动重试**(notes/32):429/529/500-504 指数退避+Retry-After;401/403/422 不重试;SSE error 帧→重试判定(notes/32 D1~D6);max_turns 退出补孤立 tool_result(is_error) | notes/05 §2.4, notes/32 |
| 09 | P2 | `/init` 初始化脚手架:创建 `.jcc/settings.json` + `.mcp.json` 默认模板;文件已存在→提示跳过(不覆盖);目录不存在时自动创建 | **已实现**(round 35,notes/36;round 72 补 _example 模板,notes/71;round 122 补 deny 正则示例,notes/134) | notes/36, notes/71, notes/134 |

**消息规范化**(FR-01 内部步骤,发送 API 前):
1. 过滤空消息
2. 合并相邻同角色消息(拼接内容块)
3. role=user/assistant 严格交替

### 3.2 工具集(6 个,P0)


#### FR-07b 自动压缩(完整流程,v0.2,来自 notes/03 + notes/12)

| 项 | 规格 |
|---|---|
| 触发 | 每轮 API 请求前:estimate(session 消息) > contextLimit - buffer(默认 200000-20000)即进入压缩路径 |
| 分级 | ① 微压缩视图(MicroCompactor 清旧工具结果,零成本,仅请求视图不落盘);仍超 → ② 全量压缩 |
| 边界 | 尾部按条贪心凑 keep.tokens(默认 8000,env `JCC_COMPACT_KEEP_TOKENS`);不拆 tool_use/tool_result 对;至少保留 1 条 |
| 序列化 | 喂总结模型前瘦身:[User]/[Assistant]/[Tool call]/[Tool result] 前缀;工具输出超 2000 字符截断加 `[truncated]` |
| 总结调用 | 同 provider;`tools=[]`;maxTokens ≤ 4096(env `JCC_COMPACT_SUMMARY_TOKENS`);单条 user 消息 |
| 摘要模板 | 五段式交接文档(中文):Objective / Important Details / Work State(Completed/Active/Blocked)/ Next Move / Relevant Files;保留精确路径/符号/命令/错误串;不提压缩过程 |
| 旧摘要合并 | 有旧摘要 → prior-summary + 新会话合并更新,冲突 conversation 赢 |
| 落盘 | JSONL 追加 `{"type":"compaction","summary":"...","preservedMessages":N}` 行,后续保留消息重写;resume 时可重建 |
| 请求注入 | 摘要**前置 system prompt**(Claude Code 权威做法,notes/11 §4),不插入消息数组 |
| 失败 | LLM 失败/空摘要 → 跳过本次压缩,循环继续不崩;总结 prompt 自身超窗 → 跳过(防"压了又满"死循环) |
| 手动 | `/compact` 命令强制触发一次全量压缩 |
| 依据 | notes/03 §1, notes/11 §6, notes/12 §1(源码细节)/§2(决策) |#### FR-10 Bash

| 项 | 规格 |
|---|---|
| 参数 | `command`(string,必填);`timeout`(ms,默认120000,上限600000);`description`(string,可选) |
| 输出 | `{stdout, stderr, exitCode, truncated: boolean, cwdReset?: boolean}` |
| 执行 | ProcessBuilder → 每命令独立进程;POSIX `sh -lc`,Windows `powershell -NoProfile -Command` |
| 权限 | **内置只读命令集**:ls/cat/echo/pwd/head/tail/grep/find/wc/which/diff/stat/du/cd + 只读git → 免问;其余逐条问 |
| 超时 | 默认120s,超时destroyForcibly(先destroy再destroyForcibly兜底,杀子进程靠OS行为);输出上限30k字符截断并标注`[truncated]`;**上限截断**:生效超时 = min(requested>0?requested:默认, 上限),上限默认600000(notes/29 D1);**env 双界**:`JCC_BASH_DEFAULT_TIMEOUT_MS`(默认120000)/`JCC_BASH_MAX_TIMEOUT_MS`(默认600000)覆盖默认与上限(notes/29 D2);timeout schema 描述注明默认/上限(notes/29 D4) |
| cwd | 主会话cd在项目目录内延续(通过ToolContext.cwd传递);出界→重置并注明 |
| 跨平台 | **Windows 真机发现**:PowerShell 下 `ls -la` 失败(别名 Get-ChildItem 不认识 POSIX 参数);系统提示词已加提示(ls/dir 即可);系统提示词里已更新 |
| 安全 | v0.1:权限门兜底(Windows无沙箱);v0.2:AST安全分析参考(PDF ch15.3) |
| 依据 | notes/02 §D, notes/04, spec 03 §5.1, PDF ch5.4, 附录B(常量) |

#### FR-11 Read

| 项 | 规格 |
|---|---|
| 参数 | `file_path`(string,必填);`offset`(int,可选,行号起始);`limit`(int,可选) |
| 输出 | 文本文件:行号窗+行内容;目录:条目列表(≤200);空文件:提示 |
| 大文件 | 超1MB截断标注`[文件过大,已截断]` |
| read-before-write | 成功后markRead(path, mtime, size)到FileStateCache,供Edit/Write校验 |
| 权限 | 只读+路径在cwd内→自动放行 |
| 依据 | spec 03 §4.1, notes/02 §D |

#### FR-12 Edit

| 项 | 规格 |
|---|---|
| 参数 | `file_path`;`old_string`;`new_string`;`replace_all`(bool,默认false) |
| 校验链 | ① new≠old → ② FileStateCache有记录(未读报错"请先Read") → ③ mtime未变(变了报错"文件被外部修改,请重新Read") → ④ old存在 → ⑤ 除非replace_all,否则old唯一(不唯一报错) |
| 输出 | `"已替换 N 处"` + 文件名 + 旧/新文本片段 |
| 写后 | 更新FileStateCache(新mtime+size) |
| 引号 | 可选:直引/弯引归一化(先不做,v0.2) |
| 多文件编辑 | **不做批量 Edit 工具**(生态一致:官方 Edit 即单文件;多文件 = 单轮多次 Edit 调用,AgentLoop 已支持逐执行/同批喂回;notes/28 D1)。并行加速由 **D4 并行工具执行**兑现(方向编号说明见 §7 表前注) |
| 依据 | notes/02 §D, spec 03 §4.3, notes/05 §2.5, notes/28 |

#### FR-13 Write

| 项 | 规格 |
|---|---|
| 参数 | `file_path`;`content`(string) |
| 行为 | 路径cwd内→父目录不存在则自动创建;覆盖或新建;写后markRead |
| 输出 | `"已新建/已覆盖 filename (N字符)"` |
| 权限 | 非只读→逐条问(可"本次会话记住") |
| 依据 | spec 03 §4.2, notes/02 §D |

#### FR-14 Glob

| 项 | 规格 |
|---|---|
| 参数 | `pattern`(string,必填,glob语法如`**/*.java`);`path`(目录,默认".") |
| 输出 | 文件相对路径列表(≤100,按修改时间降序);超限标注共N个/显示前M个 |
| 实现 | Files.walk + PathMatcher;跨平台`/`分隔符由PathMatcher自动处理 |
| 依据 | spec 03 §6.1 |

#### FR-14b Grep

| 项 | 规格 |
|---|---|
| 参数 | `pattern`(regex,必填);`path`(目录,默认".");`glob`(可选,文件过滤如`*.java`);`output_mode`(`files_with_matches`默认);`head_limit`(默认250) |
| 输出 | mode=files_with_matches:文件列表;mode=content:`file:line: 行内容`(行≤200字符,超出截断) |
| 实现 | 遍历文件+Pattern匹配;v0.2可接ripgrep;跳过.git/.svn等 |
| 依据 | spec 03 §6.2 |

#### FR-15 RepoMap(v0.2,来自 notes/06 aider 学习)

| 项 | 规格 |
|---|---|
| 参数 | `path`(目录,默认".");`max_tokens`(int,声明预留,**当前未参与计算**——实际体量由 MAX_SYMBOLS=200 与 TruncateService 兜底控制,与实现 javadoc 同口径,notes/215) |
| 输出 | 仓库结构图:文件→类/方法签名+行号(只含定义,省略函数体) |
| 排序 | **v0.2 现状**:按文件修改时间降序(最近改动优先,截断时保留最相关文件,参照 aider);chat_files 权重与 PageRank 排序为 v0.3+ 演进方向(未实现,notes/222 G39) |
| token 控制 | 默认1024;有 chat_files 时 repo-map 占1/8;无文件时可占8倍(看清全貌) |
| 实现 | v0.2:Grep 近似(grep `class/interface/public .*\\(`  提取签名,零依赖);v0.3+:tree-sitter-java(JNI)精确提取 def/ref |
| 依据 | notes/06 §1,aider_repomap.py |

**核心洞察**:`不是把文件内容塞给模型,而是给模型一张"地图"——让它知道去哪找。` 这比盲目读文件高效 10 倍。

#### FR-16 TruncateService(v0.2,来自 notes/06 opencode 学习)

| 项 | 规格 |
|---|---|
| 行为 | 公共输出截断服务,替代各工具自行截断;统一接口:`truncate(output, maxChars) → {content, truncated, outputPath?}`(maxChars≤0 → DEFAULT_MAX_CHARS=30k,notes/216 G33) |
| 超限 | 超 maxChars → 截断内容 + truncated 标记;**v0.1 现状:outputPath 恒为 null(预留字段)**,落盘 tool-results/ 为 v0.2 演进方向(未实现,notes/226) |
| 依据 | opencode Truncate, notes/05 §2.6, notes/06 §2 |

#### FR-17 工具并发标记(v0.1 起)与并行执行(v0.4+,来自 notes/31,方向 D4)

| 项 | 规格 |
|---|---|
| 串行基线 | v0.1~v0.3 全串行;每个工具 schema 预留 `isConcurrencySafe` 标记(只读工具=true,写工具=false) |
| 并行判定(notes/31 D1) | 只读工具(readOnly=true)或 Bash 只读命令 → 可并行;写工具(Edit/Write/Bash 写命令)/ASK 条目 → 串行(副作用、共享缓存、mtime 竞争) |
| 执行规则 | 单轮多 ToolUse:可并行集并发(虚拟线程批执行),写工具串行;结果按 **toolUses 原顺序**收集(与官方"id 配对"兼容,D2);某条失败回 is_error 不中断整批(D3) |
| 权限顺序 | 并行前先裁决;ASK 条目不入并行批,回退串行询问执行(D4) |
| 结果格式 | 全部 tool_result 同一条 user 消息(现状已满足);顺序 = tool_use 顺序 |
| 系统提示 | 工具纪律段补官方并行引导短版(notes/31 D6) |
| 不做 | 流式半途执行、幂等键注入(写串行,不需要)、限流 semaphore(D7) |
| 依据 | notes/01 §5, notes/31 |

#### FR-18 ToolSearch 工具检索(v0.4+,来自 notes/30,方向 D3)

| 项 | 规格 |
|---|---|
| 参数 | `query`(string,必填) |
| 行为 | 匹配全部注册工具(内置 + MCP)的名称与描述(子串,大小写不敏感);返回命中列表(name+description+来源 server/内置);无命中 → 返回全量工具名清单 |
| 定位 | 只读工具(readOnly=true,自动放行);注册为普通 Tool,ToolRegistry 可查 |
| 不做 | deferred/延迟加载(schema 全量发送,工具规模 <100 合理;超限升级路径=官方 ToolSearch 延迟加载,notes/30 D4);list_changed 动态刷新(官方实现有静态快照缺陷,notes/30 §2);语义检索(NFR-7 依赖最小,纯子串匹配) |
| 系统提示 | 工具纪律段补引导:"工具找不到时先调 ToolSearch(query) 查可用工具" |
| 依据 | 官方 Tools reference(ToolSearch), notes/30 |

### 3.3 权限与安全(FR-20~23)

**权限决策树(严格顺序)**:
```
1. deny规则命中(Tool/Tool(prefix*),含 settings 文件)→ DENIED
2. bypassAll(--dangerously-skip-permissions) → ALLOWED(警告输出)
2.5 plan 模式(notes/25 D3):非只读工具 → DENIED(提示"plan 模式禁止修改");只读照常
3. tool.isReadOnly && 路径在cwd内 → ALLOWED
4. Bash:命令首词在内置只读集 → ALLOWED
5. allow规则命中(settings 文件 + 会话记忆)→ ALLOWED
6. 其余 → ASK(交互四选项:允许一次 / 本次会话 / 永久允许[仅Bash] / 拒绝)
```

**工具内 ask 机制**(v0.2,来自 opencode ToolContext.ask + notes/13):
```java
// v0.2 已实现:工具内部可主动请求权限(动态场景,如 Read 越界),回调走 gate+approver;
// 非交互层(headless)默认拒绝;Edit/Write 越界仍硬拒(FR-22)
ToolContext.PermissionAsker askPermission:  bool ask(toolName, input, reason)
```
- 规则来源合并:全局 `<JCC_HOME|家目录>/.jclaudecode/settings.json` → 项目 `<cwd>/.jclaudecode/settings.json`(列表累加,deny 优先;旧 `.jcc/settings.json` 双读兼容)
- 会话记忆:"本次会话允许"存 PermissionGate 内存(Set,`Tool(exact)` 形态,不落盘)
- 永久允许:仅 Bash 命令可写进项目 settings(Edit/Write 拒绝,官方口径 notes/04 §1)

| FR | 优先级 | 规格 | 依据 |
|---|---|---|---|
| 20 | P0 | 默认:只读自动/写和命令问;**v0.2 已实现**:决策枚举(允许一次/本次会话/永久允许/拒绝);"本次会话"存 PermissionGate 内存;永久仅 Bash 命令写项目 settings | notes/04, notes/05b §25, notes/13 §3 |
| 21 | P0 | 工具被拒/抛异常→`{type:'tool_result',tool_use_id,content:'...',is_error:true}`回给模型 | notes/02 §D |
| 22 | P0 | 文件类工具默认只操作cwd内;路径逃逸→DENIED+可读错误提示 | notes/04 §4 |
| 23 | P1 | 命令级规则(前缀匹配);**v0.2 已实现**:设置分层 `<cwd>/.jclaudecode/settings.json` → 全局 `<JCC_HOME\|家目录>/.jclaudecode/settings.json`,列表合并、deny 优先;破 JSON 警告跳过不崩(旧 `.jcc/` 双读兼容,notes/379) | notes/05b §25, notes/13 §1/§3 |

**权限主值提取**:
- Bash: `input.command`
- Read/Write/Edit: `input.file_path`
- Glob/Grep: `input.path`

**规则语法**(v0.1 简化版):
- `Tool` 或 `Tool(*)`:匹配全部
- `Tool(exact)`:精确匹配
- `Tool(prefix *)`:前缀通配
- v0.1 不做:复合命令拆分、wrapper 剥离、参数级规则(官方细节见 notes/04 §2)

**设置文件格式**(v0.2,notes/13 §1.4,严格 JSON;破 JSON → 警告跳过该层):
```json
{
  "permissions": {
    "allow": ["Bash(npm run lint)", "Bash(npm run test *)"],
    "deny":  ["Read(./.env)", "Read(./.env.*)"]
  }
}
```
- 分层:全局 `<JCC_HOME|家目录>/.jclaudecode/settings.json` → 项目 `<cwd>/.jclaudecode/settings.json`;列表**合并**,deny 优先;写永远落 `.jclaudecode/`
- "永久允许"由交互层写入项目文件 `permissions.allow`(仅 Bash 命令,exact 规则)
- 会话记忆(`Tool(exact)`)不落盘,仅当前进程内存

### 3.4 CLI 界面(FR-30~33)'

| FR | 优先级 | 规格 | 依据 |
|---|---|---|---|
| 30 | P0 | 交互模式:流式文本增量(System.out.print) + ToolObserver显示"⚙ ToolName {input}" / "✔ ToolName 完成 — preview";权限询问:读stdin | FR-30 |
| 31 | P1 | 斜杠命令:`/exit`(退出);`/help`(帮助);`/compact`(**已实现**=手动全量压缩);`/clear`(**v0.34 已实现**=Session.reset 清空会话+重置转写文件,不可逆,双端);`/model <name>`(**v0.2 已实现**=会话内切换,无参显示当前;重启 --model/-m 旗标) | PDF ch31 输入管道, notes/14 §3 D2, notes/304/305 |
| 32 | P2 | 区块式 UI:**SP1 已实现**(滚动式);**SP2a 已实现(v0.4)**:alt-screen 全屏 + header 状态栏(模型·token·会话)+ 消息列表(↑↓/PgUp/PgDn 滚动)+ 输入行(编辑/Enter 提交/ESC 退出/Ctrl+L 重绘)+ Ctrl+C;JLine3 终端层 + 自研行缓冲差分渲染(Layout);工作线程跑 loop、主线程渲染读键(Listener/ToolObserver 回调接缝);/exit /compact /model 可用;**SP2b 已实现**:底部工具面板(Tab 折叠,最近 50 条事件)、Home/End 跳消息顶/底、←→ 移动输入光标、权限询问协作式弹窗(y/s/p/n);**SP2c 已实现**:主题(Palette default/plain,环境 JCC_THEME + 会话内 /theme [default|plain];**v0.33 持久化**:settings.json theme 字段 > env 优先级,/theme 写盘 fail-soft,重启保持)、斜杠命令提示行(输入以 / 开头)、Ctrl+U 清输入、空会话欢迎占位;非 tty/JCC_ANSI=0/JCC_TUI=0/初始化失败 → 回退 SP1 | notes/18, ADR-008 |
| 33 | P1 | headless:`-p "任务"` → 单次循环 → 输出 JSON `{stopReason,toolTurns,text}`;写操作默认拒绝(Approver.alwaysDeny);退出码:0成功/1错误/2上限;**真机验证:默认 60s 超时不够编辑场景,需增至 120s 或可配** | PDF ch31, 真机验证 |

**输入管道(v0.1 最小)**:
- 读stdin → strip → 空行跳过 → `/exit`/`quit`退出 → 其余作为userText进入loop
- v0.2+: slash命令解析、@提及自动读文件、粘贴图像

### 3.5 Provider 抽象(FR-40~43)

**ChatProvider 接口**:
```java
interface ChatProvider {
    ProviderInfo info();
    AssistantTurn stream(TurnRequest, Listener) throws IOException, InterruptedException;
}
// TurnRequest{system, messages(List<Message>), tools(List<ToolSpec>), maxTokens}
// AssistantTurn{blocks(List<ContentBlock>), stopReason}
```

| FR | 优先级 | 规格 | 依据 |
|---|---|---|---|
| 40 | P0 | **Anthropic**:流式SSE→content_block_start/delta/stop + message_delta;tool_use的input_json_delta累积;stopReason映射 | notes/01 §1, notes/05 |
| 40b | P0 | **OpenAI 兼容**:`POST {baseURL}/chat/completions` stream;tool_calls delta by index 累积;finish_reason `tool_calls`→`tool_use` / `stop`→`end_turn` / `length`→`max_tokens` | notes/05 §2.9(协议), PDF streaming |
| 41 | P0 | 工厂:JCC_PROVIDER env(默认anthropic);ANTHROPIC_API_KEY/OPENAI_API_KEY+OPENAI_BASE_URL+OPENAI_MODEL;**v0.2:fromEnv(modelOverride) 支持 --model 旗标覆盖 env** | ADR-002, notes/14 §3 D1 |

| 42 | P0 | key只从环境变量读,不进仓库/日志/JSONL/终端回显 | NFR-3 |
| 43 | P1 | 不支持streaming的端点走非流式降级(v0.1不做;两家都支持stream) | ADR-002 开放问题 |

### 3.6 系统提示词(FR-06 详细)

**v0.1 内置默认提示词**(中文,见`SystemPrompts.java`):
```
你是 jClaudeCode —— 一个运行在终端里的 AI 编程助手,工作在一个本地代码仓库中。
你的任务:帮用户阅读、修改、测试代码。需要动手时请调用工具,不要凭空假设文件内容。

工具使用纪律:
- 改代码前先 Read;不确定位置用 Glob/Grep
- 工具结果要仔细读;失败先诊断
- 每条 Bash 只做一件事;换目录写 `cd x && 命令`
```

**动态上下文注入**(v0.2 加):
```
当前工作目录:{cwd}
操作系统:{platform}
当前日期:{date}
```

**分层组装**(v0.4+,notes/26 D1~D5):单层 DEFAULT 改为按优先级 merge:
```
L3 --system-prompt <file> 存在 → 覆盖 default(缺失 → 警告用 default)
L2 SystemPrompts.DEFAULT(内置默认:角色+工具纪律+输出要求)
L1 settings.json system_append → 追加在末尾
每轮注入: 动态上下文段({cwd, platform, date}) + 系统提示 + system_append
```
裁剪:override/coordinator/agent 定义层不建(单 agent 无对应概念,notes/26 开放项);
cache_control 分块留 P2(Anthropic 专属,OpenAI 兼容不可用)。

**v0.1 不做**:override/coordinator/agent定义分级(v0.4 已做 L3/L1 两层,见上);Prompt Cache 分块标记(留 P2)。

### 3.7 会话持久化(FR-04 详细)

**JSONL 格式**(中立模型序列化):
```jsonl
{"type":"session_meta","sessionId":"...","provider":"anthropic","model":"claude-sonnet-4-6","createdAt":"..."}   <!-- v0.2 已实现:新会话首行落盘;resume 时读出作为默认模型;压缩重写时保留 -->
{"type":"compaction","summary":"## Objective\n... 五段式交接文档 ...","preservedMessages":6}   <!-- v0.2+:压缩点;resume 时重建摘要并前置 system -->
{"role":"user","content":[{"type":"text","text":"..."}]}
{"role":"assistant","content":[{"type":"text","text":"..."},{"type":"tool_use","id":"...","name":"Bash","input":{...}}]}
{"role":"user","content":[{"type":"tool_result","tool_use_id":"...","content":"...","is_error":false}]}
```

**存储**: `~/.jcc/projects/<cwd归一化>/<sessionId>.jsonl`;每条消息先追加再进下一轮(先持久化后执行)。


### 3.8 MCP 扩展(FR-50~54,v0.3+,来自 notes/15/20/21)

| FR | 优先级 | 规格 | 依据 |
|---|---|---|---|
| 50 | P1 | **配置**:读 `<cwd>/.mcp.json`(生态约定):`{"mcpServers":{"名字":{"command":"...","args":[...]}}}`(stdio,缺省)或 `{"url":"https://...","headers":{...}}`(Streamable HTTP);文件缺失→无 MCP;解析失败→警告跳过 | 生态约定, notes/15 §6, notes/20 §4 |
| 51 | P1 | **JSON-RPC + 传输**:stdio(默认)或 Streamable HTTP(v0.3+,ADR-009);id 递增关联请求响应;忽略通知与无关 id;JSON-RPC error→可读异常;握手:initialize(协议版本 2025-03-26)→ initialized 通知 →tools/list;HTTP 会话:`Mcp-Session-Id` 带后续请求,404→重握手;**POST SSE 响应流容忍**:读完整流返回 id 匹配的 response,流内 server 插发的通知/请求跳过(notes/23);**旧 HTTP+SSE 兼容(2024-11-05)**:POST init 成功→新协议;400/404/405→GET 等 SSE `endpoint` 事件→旧双端点(send=POST endpoint、receive=读 GET 流 message 事件);401/403/5xx 不降级直接报错;**GET 下行流(NEW 模式,round 34,notes/35)**:initialize 握手后可选开 GET SSE 流接收 server 主动 requests/notifications 入推送队列;GET 非 2xx(如 405)→ 静默降级纯 POST;`JCC_MCP_GET_STREAM=0` 可关 | 官方 spec §1/§2, notes/20 §2, notes/22, notes/23, notes/35 |
| 52 | P1 | **工具适配**:MCP 工具包装为 Tool(`工具名 = <server>_<tool>`);parameters 透传 inputSchema;readOnly=false → 默认 ASK(调用前用户同意,官方安全强制);description 视为不可信,原样透传 | notes/15 §4 |
| 53 | P1 | **生命周期与容错**:交互/resume 会话启动时连接并注册工具;单 server 连接失败→警告跳过不崩;会话退出统一关闭(destroy 子进程 / DELETE 会话);headless(-p)不连 MCP | notes/15 §3/§5, notes/20 §2.3 |

> **能力边界(round 292,notes/228 G43)**:server→client 的 **request**(如 sampling/createMessage、roots/list)暂不支持——推送队列对其仅打含 method 名的警告(ADR-013,含解除条件);notification 正常消费(FR-51)。
| 54 | P1 | **resources/prompts 消费**(v0.3+,ADR-010):握手读 capabilities;声明则注册包装工具 `mcp_<server>_read_resource`(参数 uri;附可用资源/模板清单)与 `mcp_<server>_get_prompt`(参数 name+可选 arguments);只消费 text 块,image/audio/blob 跳过并标注;权限:list 自动、read_resource **ASK**(读 server 数据)、get_prompt 自动 | notes/21 §1~§5, ADR-010 |
| 55 | P2 | **OAuth 认证**(v0.4,R187-R234):WWW-Authenticate challenge 解析(`authorization_endpoint=`,带/不带引号,notes/147 D2);PKCE(code_verifier 43 字节 base64url + S256 challenge,RFC 7636,notes/147 D3);授权 URL(response_type=code+client_id+challenge+redirect_uri,RFC 6749 §3.1.2.2 逐字节匹配——round 234 修复硬编码无端口缺陷,notes/184);token 换取(POST form-urlencoded grant_type=authorization_code,非 200/缺 access_token→IOException 含状态码,G11);refresh 静默刷新(grant_type=refresh_token,G12);Bearer 自动附加(tokenManager 传给 HttpTransport,null=无 OAuth,notes/201);端到端授权流 OAuthTrigger(localhost 随机端口回调收 code→换 token→返回 TokenPair,180s 超时,notes/174);token 仅内存不落盘(notes/157 D4) | RFC 6749/7636, notes/147/149/156/157/158/201/174/184 |

**不做(v0.3)**:sampling / 订阅与变更通知 / 二进制内容 / 分页追页 / annotations 过滤 / completion API / 旧 HTTP+SSE 传输探测 / 批处理发送(官方 MAY,按需再加)。GET 下行流已实现(round 34,见 FR-51);Last-Event-ID 重放、下行 response 处理仍不做(notes/35 D6)。

### 3.9 GraalVM 打包(FR-60,v0.3,来自 notes/17)

| 项 | 规格 |
|---|---|
| 产出 | `./mvnw -Pnative -DskipTests package` → `target/jcc`(Windows:`jcc.exe`),单文件原生二进制,无 JVM 依赖 |
| 配置 | pom `native` profile:native-maven-plugin **0.11.1**(GraalVM 21.0.12 = 无 gu,需新插件;imageName=jcc / mainClass);buildArgs:`--no-fallback` / `--enable-url-protocols=http,https` / `-H:+ReportExceptionStackTraces` |
| 验证(2026-09-06) | **GraalVM 21.0.12+7.1 已接入**:rechability 元数据自动拉取(jackson/jna),native-image 命令实际执行;**Windows 阻塞点:需 VS2022 Build Tools(C++ 桌面开发)提供 vcvarsall/cl.exe 链接工具链,本机缺失**;装好后同命令即成 |
| 反射元数据 | `src/main/resources/META-INF/native-image/dev.jclaudecode/reflect-config.json` 等,由 native-image-agent 在测试运行期采集后入库;单测守护 JSON 可解析 |
| 前提 | 本机需 GraalVM JDK 21(native-image 内置);构建命令见 USAGE |
| 目标 | 冷启动 <100ms(NFR-2 对比 jar 直启 ~1s);交互/headless/工具全量可用 |
| 依据 | notes/17 §2~§4 |
## 4. 非功能需求(NFR)

| NFR | 要求 | 数字 |
|---|---|---|
| NFR-1 平台 | JDK21+;Windows/Linux/macOS一等公民 | shell差异通过ShellRunner抽象;测试需三平台冒烟(至少Win+Linux) |
| NFR-2 性能 | 冷启动≤5s(jar直启);流式首字≤3s(网络正常时);不跑后台服务 | 目标对标:PDF ch45 TTFT<300ms(本地) |
| NFR-3 安全 | API key仅环境变量;不在仓库/日志/JSONL/终端回显;--dangerously-skip-permissions醒目警告 | 环境变量读取,绝不写文件 |
| NFR-4 可靠性 | 网络/API/解析错误→可读错误→回到输入态;SSE坏帧跳过;先持久化再进下一轮;中断不丢已落盘消息 | try-catch + 恢复路径 |
| NFR-5 数据 | 会话仅存~/.jcc/(gitignore);零遥测;不做任何上报 | NFR-5 |
| NFR-6 可维护 | 包分层 loop/llm/tool/session/model/cli;依赖单向;关键机制配ADR | 依赖方向:TUI→Loop→{Provider,Tool} |
| NFR-7 依赖最小 | jackson-databind+junit-jupiter;**v0.4 豁免追加 jline(全屏 TUI 终端层专用)**;无其它框架 | 编译后jcc.jar~2.3MB(+jline ~1MB v0.4) |
| NFR-8 语言 | v0.1 UI中文输出(与开发者语言一致) | 可改 |
| NFR-9 可测性(round 31,notes/33) | llm 覆盖率 ≥60%、cli ≥50%;Provider 包私有构造器接缝(URL/HttpClient 可注入,public 工厂保生产默认);Cli 参数解析为纯函数(parseArgs→CliConfig);interactive/resume 共用 runRepl;守护测试锁定默认行为 | 构造器注入 + 包私有接缝 + 函数抽取(notes/33 D1~D6) |
| NFR-10 估算精度(round 32,notes/34) | token 估算对 CJK 误差压到 ±30% 内(码点分类:ASCII 4 字符/token、CJK ~1.2 字符/token、其余 ~2);超限时 OVER_LIMIT 可达(usageRatio 不夹断);不引 tokenizer 库(NFR-7),精确计数留 count_tokens API 升级路径 | 码点分类估算 + 去夹断(notes/34 D1/D2/D4) |

**性能常量**(来自 spec/PDF,硬编码或env可配):
| 常量 | 值 | 说明 |
|---|---|---|
| BASH_DEFAULT_TIMEOUT_MS | 120000 | Bash 默认超时(2分钟) |
| BASH_MAX_TIMEOUT_MS | 600000 | Bash 最大超时(10分钟) |
| Bash 输出上限 | 30000字符 | 超出截断并标注 |
| Read 文件上限 | 1MB字符 | 超出截断并标注 |
| Read/Glob 结果上限 | 100条 | Glob最多返回100文件 |
| Grep head_limit | 250 | Grep默认最多250行 |
| 压缩尾段预算 | 8000 token | keep.tokens(env `JCC_COMPACT_KEEP_TOKENS`);不足整条往前吞,不拆工具对 |
| 总结输出上限 | 4096 token | env `JCC_COMPACT_SUMMARY_TOKENS`;总结调用 tools=[] |
| 总结序列化截断 | 2000 字符 | 喂总结模型的工具输出截断(加 [truncated]) |
| 工具并发 | 1(串行) | v0.1全串行;schema预留readOnly标记 |
| max_tokens | 8192 | 每轮输出上限(可通过env覆盖) |
| max_turns | 30 | 防失控上限 |
| 压缩有效窗口 | context - max(output, buffer) | buffer=20000(env `JCC_AUTO_COMPACT_BUFFER`);超窗自动压缩(v0.2 已实现) |

## 5. 外部接口

| 接口 | 协议 | 端点 |
|---|---|---|
| Anthropic | HTTP POST + SSE streaming | `https://api.anthropic.com/v1/messages` |
| OpenAI 兼容 | HTTP POST + SSE streaming | `{OPENAI_BASE_URL}/chat/completions` |
| 文件系统 | JDK NIO | 工具默认在cwd;跨目录需确认 |
| 进程 | JDK ProcessBuilder | Bash/PowerShell;每命令独立进程 |

## 6. 验收标准(DoD)

> **编号约定(2026-09-07 补)**:本表 **A1~A6 = 验收项**(Acceptance)。
> 另有 **D1~D4 = 改进方向**(Direction,见 notes/28~31:多文件编辑 / Bash 超时 /
> ToolSearch / 并行工具执行)。历史上两者都用过 A1~A4 造成同号异义,
> 自 round 29 起统一:验收用 A,方向用 D。

| 编号 | 验收 | 验证方法 |
|---|---|---|
| A1 | 真实小仓库"修bug并跑测试"闭环(需用到Bash+Read+Edit/Grep);人工确认权限 | 运行jcc.jar,给出任务描述,观察工具调用链 |
| A2 | Ctrl+C中断 / 权限拒绝 / 网络错误三条路径:不崩、不丢消息、可读提示 | 人为触发三场景 |
| A3 | JSONL正确落盘,逐行=API中立形态消息,人工可校验 | cat ~/.jcc/projects/.../xxx.jsonl |
| A4 | `./mvnw test` 通过;冷启动≤5s;Windows+Linux 冒烟 | ./mvnw test + time java -jar |
| A5 | README(真实使用说明) + SRS(本文档) + ADR-001~004 + notes/01~05b 齐全 | git log |
| A6 | 切到OpenAI兼容端点(本地Ollama)跑同一最小任务→通过 | 设JCC_PROVIDER=openai |

## 7. 路线图(与PLAN.md同步)

- **v0.1+(基本完成)**:骨架 + 双 Provider + 权限门 + --resume + token 估算 + 微压缩 + 7 工具真机验证
- **v0.2(完成)**:✅ resume ✅ token 估算分级 ✅ 自动压缩 ✅ /compact ✅ 权限规则文件 ✅ 工具内 ask ✅ --model//model(含 resume 恢复会话模型)
- **v0.3(收尾)**:✅ MCP client ✅ 区块式 UI v0.1 ✅ GraalVM 打包配置(原生构建待 GraalVM 环境)
- **v0.4(进行中)**:✅ SP2a ✅ SP2b ✅ SP2c(主题/斜杠提示/Ctrl+U/空态);全屏 TUI 三子项完成,后续打磨按需;双轨降级共存
- **v0.3+**:`--model`、MCP client、区块式TUI、GraalVM打包

## 8. 开放问题

- **/init 命令(round 35,notes/36;notes/379 起路径更新)**:交互 `/init` 斜杠命令,创建项目 `.jclaudecode/` 骨架(`settings.json` + `skills/` `commands/` `agents/`)+ `.mcp.json` 默认模板;文件已存在时提示跳过(不覆盖);FR-01 补 `/init`。

1. 系统提示词默认文案(v0.1中文版已写;英文版是否需要?可选)
2. 本机api.anthropic.com / 各家端点连通性(需实测;不确定可配HTTP_PROXY)
3. headless JSON结构(单行 vs 格式化;v0.1单行即可)
4. Bash工具的cd延续策略(v0.1:shell内&&自然延续,跨命令不延续,description提示)
