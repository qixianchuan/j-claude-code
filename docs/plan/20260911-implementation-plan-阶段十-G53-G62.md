# jClaudeCode 迭代计划 · 阶段十 G53~G62(2026-09-11)

> 承接:阶段三(R393~R402)对齐 soloncode-ref 收官后,上游阶段四~九(notes/342~362,
> 424 轮 · 611 测试 · v0.5.0)走完质量与发布主线(UiState 双锁/native 冒烟打通/
> OAuth state/release 演练/版本推进/文档覆盖制/README 英文版)。
> 本阶段输入是**横向对标**(notes/363:对 Codex CLI、Gemini CLI、Aider、Claude Code、
> OpenCode、Goose 的 2026-09 现状调研)。主题:**成本效率、自动化层与能力面补齐**。

## 1. 现状快照(依据:git HEAD a2f29db + README/SRS 覆盖制状态行)

- **进度**:round 424 → 本轮 R425 调研 · 611 测试全绿 · 342 份笔记(至 362) · **v0.5.0**(pom=VERSION=dist) · dist 0.5.0 jar+exe 校验链 OK
- 上游阶段四~九闭环项(与本计划相关):UiState 双锁、OAuth state、native 冒烟环境——**候选池已清,这些不再重复排**
- **红线不变**:零第三方运行时依赖 + 双 Provider 中立 + 纯终端 + native 兼容
- 本计划每条均已过"现状核实"闸门(对当前源码 grep 确认缺失,见 notes/363 §2)
- **提交推送频率受控**(用户 2026-09-11 指示):攒多个轮次合一次有分量的提交再推

## 2. 缺口清单(G53~G62,均经源码核实)

| 编号 | 能力 | 参照 | 价值 | 成本 | 现状核实 |
|---|---|---|---|---|---|
| **G53** | 提示词缓存(Anthropic cache_control + 缓存命中统计) | Gemini CLI Token Caching、Aider --cache-prompts | **高**(长会话成本/延迟最大杠杆) | 中 | 0 处 cache_control;Usage 无缓存 token 字段 |
| **G54** | 生命周期 Hooks(命令型;PreToolUse 可阻断) | Claude Code hooks、Codex hooks | **高**(确定性自动化层;Aider 的 auto-lint/test/commit 全部变成一行配置) | 中-高 | 无任何 hooks 设施 |
| **G55** | 项目约定文件自动加载(JCC.md:全局+项目根+子目录按需) | AGENTS.md/GEMINI.md/CLAUDE.md | **高**(行业事实标准;与 memory 工具互补) | 低-中 | 无约定文件机制 |
| **G56** | 文件检查点 /restore(改文件前快照,可回滚文件) | Gemini CLI checkpointing | 中高(与 /rewind 互补:/rewind 回会话,/restore 回文件) | 中 | 无 |
| **G57** | Web Fetch 工具 | Gemini CLI、Claude Code WebFetch | 中高(联网读文档/issue;复用代理+超时基建) | 中 | 无联网工具 |
| **G58** | Todo 任务清单工具 | Claude Code TaskCreate/TaskUpdate | 中(长任务进度可见、防漏步) | 低 | 无 |
| **G59** | Bash 后台任务 + /tasks | Claude Code run_in_background | 中(长测试/构建不堵轮次) | 中 | BashTool 纯同步 |
| **G60** | 子代理 git worktree 隔离 | Codex worktree subagents | 中(并行子代理互不踩文件) | 高 | 并行子代理共写工作区 |
| **G61** | /export 对话导出 + @文件注入 | Gemini /chat share、@path | 中低(轻量高频) | 低 | 无 |
| **G62** | reasoning effort 会话内调档(/effort) | Codex /model 联动 | 低-中(已有环境变量,补会话内可调) | 低 | 仅 JCC_REASONING_EFFORT |

## 3. 循环纪律(沿用 + 新增)

- 学习→实现→验证(mvn test 全绿)→工程记录回写;notes 从 363 顺延(363 已用于本轮调研),commit 带 round 号
- 动手前先核实现状;新命令当轮同步 /help 与 README;SRS 状态行**覆盖制**(notes/361 纪律)
- **提交推送频率受控**:攒多个轮次合一次有分量的提交再推(用户 2026-09-11 指示)

## 4. 轮次计划(R425 已完成调研轮;R426 起)

### 段一 · 成本与约定底座(G53/G55/G56)——"省钱、守约、能后悔"

| 轮 | 主题 | 要点与验收 |
|---|---|---|
| R426 | 学习:Anthropic 缓存语义(notes/364) | cache_control 断点规则、cache_creation/read token 口径、TTL;定 system+tools+历史前缀的断点位置 |
| R427 | 实现:G53 提示词缓存(notes/365) | Anthropic Provider 按配置挂 cache_control(默认关,JCC_PROMPT_CACHE=1 开);Usage 扩展缓存 token 字段并进 /usage;OpenAI 侧自动缓存不加字段(中立);断言:请求体断点位置正确、缓存命中计入统计 |
| R428 | 实现:G55 JCC.md 约定文件(notes/366) | 全局 ~/.jclaudecode/JCC.md + 项目根 JCC.md 启动加载(限额截断);子目录按需(Read 触达时注入,会话内不重复);与 skills 注入去重 |
| R429 | 实现:G56 文件检查点(notes/367) | Edit/Write/Bash(写)前把目标文件快照进 .jclaudecode/checkpoints/(带轮次锚点);/restore [N] 回滚文件;容量上限自动清理;断言:恢复后字节级一致 |
| R430 | 一致性:回归+同步(notes/368) | README/SRS/工程记录;实测笔记份数 |

### 段二 · 自动化层(G54)——"hooks 一出,自动化全通"

| 轮 | 主题 | 要点与验收 |
|---|---|---|
| R431 | 学习:Claude Code hooks 语义(notes/369) | 事件集合、matcher、JSON stdin/stdout 契约、阻断语义(exit code/decision)、超时与 async 取舍;定本仓最小事件集(PreToolUse 可阻断/PostToolUse/Stop/UserPromptSubmit) |
| R432 | 实现:G54 hooks(notes/370) | settings.json 配置;命令型 hook(ProcessBuilder,stdin 注 JSON 事件);PreToolUse 返回阻断码→工具改为 is_error 拒绝;hook 崩溃/超时不炸主循环(与 invokeTool 同款兜底);安全:hook 命令是用户自己的配置,不进权限门但要超时 |
| R433 | 实现:hooks 用例固化(notes/371) | 内置示例:PostToolUse(Edit/Write)→lint 命令(Aider auto-lint 的本仓等价物);Stop→提醒跑测试;文档给 auto-commit 配方 |
| R434 | 一致性:回归+同步(notes/372) | 同 R430 |

### 段三 · 能力面补齐(G58/G61/G59/G57/G62)——"看得见、记得住、不堵车"

| 轮 | 主题 | 要点与验收 |
|---|---|---|
| R435 | 实现:G58 Todo 工具(notes/373) | TodoWrite(增删改查+状态流转)进系统提示词;TUI/REPL 渲染清单;JSONL 落盘随会话 |
| R436 | 实现:G61 /export + @文件(notes/374) | /export [md](导出会话为 Markdown);输入里 @路径 展开为文件引用(存在性校验+行数预算) |
| R437 | 实现:G59 Bash 后台(notes/375) | input.background=true 起虚拟线程任务+任务表;/tasks 查看轮询;输出按需取回;上限与清理 |
| R438 | 实现:G57 Web Fetch(notes/376) | WebFetch 工具:JDK HttpClient+既有代理/超时;HTML→文本粗提取(去 script/style,保留链接清单);默认需确认,域名白名单可放行;search 留待有可用免费源再评估 |
| R439 | 实现:G62 /effort(notes/377) | /effort [minimal\|low\|medium\|high] 会话内调档(OpenAI o 系/gpt-5 与 Anthropic thinking 都接);与 /model 面板互通 |
| R440 | 盘点:阶段十盘点(notes/378) | 扫 R426~R439;决定 G60(worktree)与 Architect 双模型是否排入下一波 |

### 段四 · 视盘点

| 轮 | 主题 |
|---|---|
| R441+ | G60 worktree 隔离 / Architect 双模型 / Codex 式 profile / Goose recipes——按盘点结论取舍 |

## 5. 取舍原则(冲突时)

1. **省钱先于炫技**:G53 缓存是唯一同时降成本和延迟的项,必排第一
2. **hooks 是杠杆点**:G54 落地后,Aider 的 auto-lint/test/commit、Goose recipes 的自动化面
   都变成用户配置而非内置功能——能力面以"最小内核+可组合"为准
3. 零依赖 + native 兼容一票否决;与既有能力重叠的(Goose recipes vs skills+goal)先核对再动手
4. 盘点无可闭环项时如实记录,不硬造工作
5. **基线声明**:任何一轮动手前先 `git log` 核实 HEAD——上游多会话并行迭代是常态,
   本计划的轮号/能力面可能已被推进,过期快照不作为动手依据(本计划制定时曾犯,见 notes/363 §0)
