# jClaudeCode — 终端 AI 编程助手(Java)

[![Java 21](https://img.shields.io/badge/Java-21-blue)](https://openjdk.org/projects/jdk/21/)
[![Maven](https://img.shields.io/badge/Maven-3.9+-orange)](https://maven.apache.org/)
[![GraalVM Native](https://img.shields.io/badge/GraalVM-Native-green)](https://www.graalvm.org/)

用纯 Java 实现的**终端 AI 编程助手**(Java 版 Claude Code):在本地代码仓库里,通过多轮
"思考 → 调用工具 → 看结果"的自主循环,帮你读代码、精确改文件、跑命令与测试。

> **项目状态**:v0.9 · 0.9.0 · 2926 个测试(2922 通过 / 4 跳过)· 430 份笔记 · 原生 exe 57.4MB(0.5.0 产物,热启 47-70ms)
> 这是一个**文档先行、学习驱动**的项目:需求见 [SRS](docs/srs.md),设计决策见 [ADR](docs/design/),
> 输入来源见[学习笔记](docs/notes/),逐轮明细见[工程记录](docs/工程记录-迭代过程.md)。

## 功能一览

| 类别 | 能力 |
|---|---|
| **交互** | REPL + 全屏 TUI · steer 插话 · 多行输入(Alt+Enter / 括号粘贴 / REPL 续行)· 运行中 ESC 取消当前轮(模型流内即时生效;工具阶段在工具边界生效,Bash 可打断并终止进程树;部分输出保留) |
| **斜杠命令** | /rewind /restore /todo /tasks(含 kill) /sessions(备注/搜索/软删) /export /effort /goal /models /status /usage /mode /history /init /theme /help 等 28 条(完整列表见下文) |
| **输入与知识** | @文件 引用展开 + 图片附件(`@shot.png` / `@img:路径`) · Skills/自定义命令 · memory 记忆 · JCC.md 分层约定 · 权限审计日志(JCC_AUDIT=0 关) |
| **子代理与 hooks** | task 子代理(串行/并行/自定义角色) · 生命周期 hooks 六事件(PreToolUse 阻断 / PostToolUse / Stop / UserPromptSubmit / PreCompact / SessionStart) |
| **协议与集成** | 无头三格式(text/json/stream-json)+ --continue + --json-schema · --serve HTTP SSE · MCP(stdio/HTTP) · OAuth(PKCE+state) · WebFetch · WebSearch · Bash 后台任务 |
| **安全与权限** | 权限模式(acceptEdits/sandbox) · Bash 安全加固 · 项目层 hooks/MCP/提示词需两步信任授权(/trust-hooks /trust-mcp /trust-prompts)+ 子进程环境变量净化——随仓库分发的配置不默认执行 |
| **健壮性** | HTTP 代理 · 分层超时 + SSE 看门狗 + 单轮总时长熔断 · 用量/预算熔断 + 提示词缓存(JCC_PROMPT_CACHE) · 文件检查点 /restore |
| **质量与演进** | 外部 review P0/P1 及 P3 遗留项全量核销、多轮复审闭环(R493~R502、R517~R520) · **全项目分期分批复审四面收官 + 两轮收口**(R541~R544:安全权限 / 循环与工具 / LLM·网络·MCP / 交互与会话,累计 P0×2+P1×10+P2×22+P3×23 全修，每批带变异验证;R545~R546 把四条纪律收口为单一出口并由 `SingleExitDisciplineTest` 在 CI 拦下) · 阶段十~十二收官(notes/378~395)+ 候选池转正批(notes/396;仅 PreToolUse 改写与 REPL 历史召回留池) |

---

## 目录

- [功能一览](#功能一览)
- [快速开始](#快速开始)
- [安装与构建](#安装与构建)
- [使用方法](#使用方法)
  - [交互模式](#交互模式)
  - [Headless 模式](#headless-模式)
  - [斜杠命令](#斜杠命令)
  - [权限管理](#权限管理)
  - [模型切换](#模型切换)
- [核心功能](#核心功能)
  - [14 个内置工具](#14-个内置工具)
  - [扩展机制](#扩展机制)
  - [MCP 集成](#mcp-集成)
  - [会话管理](#会话管理)
  - [自动压缩](#自动压缩)
  - [全屏 TUI](#全屏-tui)
- [已知限制](#已知限制)
  - [覆盖率不等于验证](#覆盖率不等于验证)
  - [项目内容信任门](#项目内容信任门)
- [配置参考](#配置参考)
  - [环境变量](#环境变量)
  - [项目配置](#项目配置)
  - [退出码](#退出码)
- [架构概览](#架构概览)
- [文档导航](#文档导航)
- [路线图](#路线图)
- [许可](#许可)

---

## 快速开始

### 前置要求

- **JDK 21+** (推荐 OpenJDK 或 GraalVM 21.0.12+)
- **Maven 3.9+**

### 三步上手

```bash
# 1. 构建
cd j-claude-code
# 用仓库自带的 Maven Wrapper(无需预装 Maven;Windows 用 mvnw.cmd)
./mvnw -q -DskipTests package

# 完整性校验(可选):发布包附带 sha256sums.txt;本地构建可比对
# Linux/macOS/Git Bash:
sha256sum target/jcc.jar
# Windows PowerShell:
# Get-FileHash target\jcc.jar -Algorithm SHA256
# Windows cmd:
# certutil -hashfile target\jcc.jar SHA256

# 2. 设置 API Key(二选一)
export OPENAI_API_KEY=sk-xxx        # OpenAI 兼容
export OPENAI_BASE_URL=https://...  # 兼容端点
export ANTHROPIC_BASE_URL=https://...  # Anthropic 自定义端点(中转/代理网关,可选)
export OPENAI_MODEL=gpt-4o-mini
export JCC_PROVIDER=openai

# 3. 启动
java -jar target/jcc.jar
```

### 快速示例

```bash
# 交互模式:进入后直接输入任务
java -jar target/jcc.jar
# 你> 帮我看看这个仓库的项目结构
# 你> /help

# 查看版本号
java -jar target/jcc.jar --version

# headless 模式:单次执行,输出 JSON
java -jar target/jcc.jar -p "列出 src/main 下的 Java 文件"

# headless 流式事件流(jq 可直消费;事件形态对齐 Claude Code)
java -jar target/jcc.jar -p "分析代码质量" --output-format stream-json | jq -r 'select(.type=="result") | .result'

# 继续当前项目最近一次会话(不用手工复制会话 id)
java -jar target/jcc.jar --continue

# 恢复已有会话
java -jar target/jcc.jar --resume <会话ID或路径>

# 只读规划模式(不修改文件)
java -jar target/jcc.jar --plan "分析项目架构"

# 自定义系统提示词(覆盖内置默认)
java -jar target/jcc.jar --system-prompt ./my-prompt.txt

# 直接执行命令(需跳过权限确认)
java -jar target/jcc.jar -p "跑一下 mvn test" --dangerously-skip-permissions
```

---

## 安装与构建

### 从源码构建

```bash
git clone https://gitee.com/qixianchuan/j-claude-code.git
cd j-claude-code

# 构建 JAR(约 5.30MB,实测 5,296,585 B)
./mvnw -q -DskipTests package

# 运行测试(当前 2926 用例:2922 通过 / 4 跳过;含覆盖率门禁)
./mvnw test
```

> **关于 `mvnw`**:本仓自带 Maven Wrapper,版本由
> `.mvn/wrapper/maven-wrapper.properties` 钉死(Maven 3.9.11)。用 `./mvnw`(Windows 为
> `mvnw.cmd`)而不是裸 `mvn`,就不必在本机先装 Maven,也不会因为装的是别的版本而
> 出现"我这能跑你那不能跑"。已装 Maven 的话 `mvn test` 同样可用。
>
> Linux/macOS 上若报 `Permission denied`,执行一次 `chmod +x mvnw` 即可。

### 推送门禁与提交树校验

推送受 `.githooks/pre-push` 门禁保护(启用方式:`git config core.hooksPath .githooks`,每个克隆一次性):推送前在 **HEAD 的干净临时 worktree** 里跑全量测试,红即拒绝——测的是"将要被推送的提交树"而非工作区,专防"工作区绿、提交树缺文件"(R506 事故类)。退出码语义:0 通过 / 1 测试未通过 / 2 环境问题(与测试失败分开报,不谎报)。逃生口:`JCC_SKIP_PREPUSH=1 git push`(显式跳过)。

门禁优先使用仓库自带的 `./mvnw`,因此不依赖本机是否装了 Maven、装的是哪个版本——这正是 R511 那次"找不到 Maven 却被当成测试未通过"事故的根治点:找不到 Maven 现在几乎不可能发生,真发生也会以退出码 2 明确报"环境问题"。

推送后可再跑 `scripts/post-push-verify.sh` 校验 **origin/master**(远端真正的内容),覆盖其它机器绕过本机门禁的推送路径。托管 CI 说明:Gitee Go 实际读取根目录 `.workflow/master-pipeline.yml`(第 68 批从 `.gitee/workflows` 迁正);但 Gitee Go 官方云端 `build@maven` 插件当前列出的 JDK 最高为 17,本仓需要 21,云端真跑需平台套餐支持或自建 JDK 21 主机组,目前仍以本地 pre-push 门禁为准。

### GraalVM 原生二进制

```bash
# 需要 GraalVM JDK + VS2022 Build Tools (Windows) / gcc (Linux)
./mvnw -Pnative -DskipTests package
# 产出 target/jcc.exe(冷启动 ~42ms)
```

### 环境变量快速配置

```bash
# 复制模板并填入密钥
cp .env.example .env
source .env
```

完整环境变量说明见[配置参考 > 环境变量](#环境变量)。

---

## 使用方法

### 交互模式

启动后进入交互式 REPL,支持:

```bash
# 直接输入任务描述
你> 帮我优化 README 的排版

# 输入 /help 查看所有命令
你> /help

# 查看当前模型
你> /model

# 切换模型
你> /model gpt-4o-mini

# 手动压缩上下文
你> /compact

# 退出
你> /exit
```

**界面说明**:
- **区块模式**(默认):每条消息一个彩色标题区块,工具行缩进显示
- **全屏 TUI**(真机 tty):JLine3 渲染的全屏界面,支持 ↑↓/PgUp/PgDn 滚动;空闲时 ESC 退出,运行中 ESC 取消当前轮
- **运行中插话**:任务运行时输入一行即进 steer 邮箱,在下一轮推理生效
- 禁用彩色:`JCC_ANSI=0`
- 禁用全屏 TUI:`JCC_TUI=0`

### Headless 模式

用于 CI/CD 或脚本调用,输出 JSON:

```bash
# 基本用法
java -jar target/jcc.jar -p "分析项目结构并生成架构文档"

# 需要自主改文件时(危险!)
java -jar target/jcc.jar -p "修复 README 中的拼写错误" \
  --dangerously-skip-permissions

# 指定模型
java -jar target/jcc.jar -p "任务描述" --model gpt-4o-mini
```

**输出格式**:标准输出为 JSON,包含 messages、tokens、duration 等字段。

`--serve` 模式(本地 HTTP SSE 服务)在收到 SIGINT/SIGTERM 时会停止接收新请求，并给在途 `/run` 最多 10 秒完成并写入会话；超时才强制停止并打印警告。

### 斜杠命令

| 命令 | 用法 | 说明 |
|---|---|---|
| `/exit` | `/exit` | 退出交互模式 |
| `/model` | `/model` | 查看当前模型、token 用量、可用模型列表 |
| `/model` | `/model <模型名>` | 切换模型(会话与历史保留) |
| `/compact` | `/compact [指示]` | 手动压缩上下文(摘要+token 统计);可带指示如 `/compact 保留所有 API 契约细节`,指示追加到摘要要求里、不替换模板 |
| `/clear` | `/clear` | 清空会话上下文并重置转写文件(不可逆,压缩点丢弃) |
| `/rewind` | `/rewind [N]` | 回退最近 N 轮用户输入及其全部产物(默认 1;不可逆;tool_use/tool_result 链整体回退) |
| `/restore` | `/restore` / `/restore <编号>` | 文件检查点回滚:无参列出检查点,带编号把文件恢复到该次 Edit/Write 之前(与 /rewind 正交:一个回会话、一个回文件;Write 新建的文件保守保留;仅覆盖 Edit/Write,Bash 写盘不在快照范围) |
| `/todo` | `/todo` | 查看任务清单(维护由模型经 Todo 工具负责;三态 pending/in_progress/completed) |
| `/tasks` | `/tasks` | 查看后台 Bash 任务(运行状态与日志路径;新→旧) |
| `/sessions` | `/sessions` / `/sessions rename \| rm \| find <关键词>` | 本项目会话管理:无参列最近 10 条;`rename <id> <备注名>` 起名;`rm <id>` **软删**(改名加 `.deleted-<时间戳>`,可手工恢复);`find <关键词>` 按内容搜索 |
| `/cleanup` | `/cleanup` / `/cleanup apply` | 会话目录垃圾清理:**默认只读报告**(扫了多少/保留多少/新鲜度保护多少/可清理多少),`apply` 才真删。判据:目录内除 `*.tmp` 崩溃残留外没有任何条目,且近 10 分钟未改动;**软删回收站与会话文件一律保留** |
| `/export` | `/export [文件名]` | 会话导出为 Markdown(默认 `jcc-export-<会话id>.md`;工具输出只留摘要) |
| `/effort` | `/effort [级别]` | 会话内调推理强度 `minimal\|low\|medium\|high`(`off` 清除;无参查看)。按 provider 分方言:OpenAI 发 `reasoning_effort`;Anthropic 发 `thinking.budget_tokens`(1k/4k/16k/32k,`JCC_ANTHROPIC_THINKING=0\|1` 可强制关/开) |
| `/usage` | `/usage [--detail [all] \| --rebuild]` | 本会话用量与成本(实测/估算分列;缓存命中/写入分档外显;成本需配 `JCC_PRICE_*_PER_MTOK`;≥3 轮附输出 token 近轮趋势);逐调用记录落盘在会话转写,`--detail [all]` 查明细,`--rebuild` 重建会话级派生视图(全局数据根 `usage/<项目键>/<会话id>.json`,系统属性 `jcc.usage.dir` 可覆盖;未知 token 显示 `?`) |
| `/audit [N] [verdict]` | `/audit` | 查看权限审计日志最近条目(默认 20 条,新→旧;按 ALLOWED/ASK/DENIED 过滤) |
| `/mcp` | `/mcp` | MCP 连接面板(每 server 状态/传输/清单规模/最近调用延迟/最近错误;TUI 端精简) |
| `/models` | `/models` / `/models <模型名>` | 从端点拉取可用模型列表 / 切换(等效 `/model <模型名>`) |
| `/goal` | `/goal <条件>` | 开启持续执行(默认上限 10 轮;`/goal status\|pause\|resume\|stop` 控制,运行中控制命令仍可用;`JCC_GOAL_VALIDATE_CMD` 配置客观验证命令) |
| `/status` | `/status` | 状态一览(provider/model、权限模式、会话、上下文占用) |
| `/mode` | `/mode [模式]` | 权限模式:`default` / `acceptEdits`(编辑免确认,Bash 仍问) / `sandbox`(只读+工作区内写) |
| `/plan` | `/plan` | 进入/退出 plan 模式(只读探索) |
| `/theme` | `/theme [plain\|default]` | 查看/设置 TUI 主题并持久化到项目 `settings.json`(重启保持;REPL 也可设置,设置后 TUI 即时生效) |
| `/init` | `/init` | 创建项目 `.jclaudecode/` 骨架(`settings.json` + `skills/` `commands/` `agents/`)+ `.mcp.json` |
| `/history` | `/history` | 最近输入历史(持久化 `<JCC_HOME\|家目录>/.jcc/history`) |
| `/doctor` | `/doctor` / `/doctor net` | 环境自检:模型来源、密钥(**只显前 4 位+长度**)、配置根与旧布局、设置与 hooks 各层、扩展清单、MCP、会话、代理;`net` 追加端点连通性(默认不出网) |
| `/diff` | `/diff` / `/diff <路径>` | 本会话改了哪些文件/改成什么样(基线=该文件最早的检查点快照;只读;与 `/restore` 同一数据源、方向相反) |
| `/help` | `/help` | 两端命令名集合一致;REPL 给完整使用帮助(用法/退出码/环境变量/示例),TUI 给多行消息区块命令索引(**仅 TUI 由 `SlashCommands.ALL` 生成**) |
| `/trust-hooks` | `/trust-hooks` / `/trust-hooks confirm` | 授权项目层 hooks(两步制;confirm 目前仅 REPL) |
| `/trust-mcp` | `/trust-mcp` / `/trust-mcp confirm` | 授权项目层 MCP 配置(两步制;confirm 目前仅 REPL) |
| `/trust-prompts` | `/trust-prompts` / `/trust-prompts confirm` | 授权项目层提示词注入面(JCC.md/skills/commands/agents/systemAppend;逐文件指纹两步制,confirm 仅 REPL) |
| `ToolSearch` | `ToolSearch <关键词>` | 搜索工具能力(按名称/描述匹配) |
| `ToolSearch` | `ToolSearch search` | 示例:搜索含 "search" 的工具 |

REPL 与全屏 TUI **命令面一致**(notes/380 起拉平,此前 `/usage` `/mode` `/init` `/history` 只有 REPL、
`/help` `/theme` 只有 TUI):上表命令两端皆可用,差异主要在呈现——REPL 输出多行、TUI 多数压成单行 notice
(`/help` 已改消息区块)。命令匹配/别名/参数边界已统一到 `SlashCommands.parse`(第 27 批,两侧只按规范化主名分派);
各命令 handler 的输出格式化与并发语义仍在两侧各自实现(输出槽抽象留待后续,见[变更集复审 §5.3](docs/code-review-2026-10-18-变更集复审.md))。

### 权限管理

**交互模式四档决策**:
| 决策 | 说明 |
|---|---|
| `y` | 允许一次 |
| `s` | 本次会话允许(同命令+主参数组合) |
| `p` | 永久允许(仅 Bash,写入项目设置) |
| `n` | 拒绝 |

**权限规则**(分层配置):
```
<JCC_HOME|家目录>/.jclaudecode/settings.json   # 全局
<项目>/.jclaudecode/settings.json              # 项目级(列表合并,deny 优先)
```

**目录口径(notes/379 起)**:配置与扩展在 `.jclaudecode/`(全局 `<JCC_HOME|家目录>/.jclaudecode/`,
项目 `<项目>/.jclaudecode/`),程序内部数据(会话转写、输入历史)在 `<JCC_HOME|家目录>/.jcc/`。
**双读单写**:读时新位置优先、回退旧 `~/.jcc/settings.json` 与 `<项目>/.jcc/settings.json`,
写入永远落 `.jclaudecode/`——老项目升级后规则照旧生效,程序也不会替用户搬文件(仅 `/doctor` 提示)。

**规则格式**:
```json
{
  "permissions": {
    "deny": ["Bash(rm -rf *)"],
    "allow": ["Bash(git commit*)", "Bash(npm test*)"]
  }
}
```

**跳过权限**:启动参数 `--dangerously-skip-permissions` (仅 CI/受信环境使用!)

### 模型切换

```bash
# 启动时指定
java -jar target/jcc.jar --model gpt-4o-mini

# 会话内切换
你> /model claude-sonnet-4-6
你> /model gpt-4o-mini

# 查看当前模型和 token 用量
你> /model
```

切换后自动显示当前 token 用量百分比,帮你了解上下文窗口占用。

---

## 已知限制

下面几条是**当前确实存在**的行为边界,不是待办清单。架构层面的完整取舍见
[ARCHITECTURE.md §8 已知取舍](docs/ARCHITECTURE.md)。

| 限制 | 影响 | 说明 |
|---|---|---|
| token 用量为码点分类估算,非精确计数 | `/status` 与 `/usage` 的数字是近似值 | 不接真 tokenizer(NFR-7 原生编译约束),按 ASCII 4 字符 / CJK ~1.2 字符 / 其余 2 字符每 token 折算(round 32,notes/34),中文误差 ±30% 内(NFR-10);估算偏低时有压缩安全垫兜底 |
| 权限规则只支持 `Tool` / `Tool(精确串)` / `Tool(前缀 *)` | `bash -lc "…"` 这类 wrapper 里的命令不好写规则 | 不剥 wrapper,规则需按原样写。复合命令(`&&` / `&` / `\|` / `;` / 换行)是**会拆段逐段校验**的,引号内的连接符是参数数据、不拆段;含重定向也会降级 |
| **路径规则按字面大小写匹配**(工具名与 Bash 命令不敏感) | Windows / macOS 上 `deny=["Read(./.env)"]` **拦不住** `.ENV`、`.Env` —— 同一份文件 | 这是刻意的:Linux 上路径大小写有语义,改成不敏感会**扩大** deny 覆盖面(误伤 `Config.java` vs `config.java`),比规则失效更糟。**在不敏感文件系统上请写前缀形态** `deny=["Read(*.env)"]`,或同时列出大写变体 |
| **只读 Bash 对含 `$` / `'` / `"` 的命令一律要确认** | `cat $HOME\notes.txt`、`grep "foo" src` 这类合法只读命令也会落到确认 | 引号与变量展开会让「按空白分词后 token 字面 = shell 语义」的前提失真:字面 `$HOME/x` 不以 `~` / `/` / 盘符开头,词法探不到,而真正执行的 shell 会展开它。黑名单天然补不完,故宁可多问一次(R519,notes/428)。反斜杠仅在 POSIX 降级——Windows 上是路径分隔符,`cat .\notes.txt` 仍免确认 |
| 项目层 `hooks` 需显式信任才生效 | 别人 clone 仓库后 hooks 静默不跑 | 这是有意的:仓库不能分发自动执行的 hook。跑 `/trust-hooks`(两步:先预览,再 confirm)后才生效 |
| 项目层提示词默认不注入 | clone 陌生仓库后,它的 skills / commands / `JCC.md` / `systemAppend` 不会直接进入上下文 | 第 67 批起走逐文件指纹信任门:跑 `/trust-prompts`(先预览,再 confirm)授权,或 headless 设 `JCC_TRUST_PROJECT_PROMPTS=1`;全局层不受门控 |
| `WebFetch` 默认拒绝环回/私网地址 | 抓 `localhost`、`127.0.0.1`、内网地址会被拒 | SSRF 护栏。确需抓取时设 `JCC_WEBFETCH_ALLOW_PRIVATE=1` 或 `jcc.webfetch.allowPrivate=1` |
| 旧布局 `.jcc/settings.json` **不自动迁移** | 需手工把内容并入 `.jclaudecode/settings.json` 再删旧文件 | `/init` 与 `/doctor` 会提示。自动搬配置属于用户决定(notes/379 取舍原则 2)。读写已分别落在同一文件上,不会出现"新文件遮蔽旧规则" |
| 会话目录名非 ASCII 时会碰撞 | 旧会话可能落到同一目录 | 已加 ASCII 兜底(附哈希),但**新建**的目录在极端情况下仍可能撞名 |
| **测试全绿 ≠ 主功能可用** | 上游装配路径可能长期 0 覆盖 | 见下"覆盖率不等于验证" |

### 覆盖率不等于验证

本轮 2926 个测试用例中，2922 个通过、4 个跳过，JaCoCo 全包覆盖率门禁为 75%（指令覆盖率 89.6%）。在 2026-10-01 那轮审查中
仍发现一个让**所有** Anthropic 流式工具调用拿不到参数的缺陷(`e305787`):

`AnthropicProvider` 把 `content_block_start` 里的 `input:{}`(官方文档明示是**占位符**)
与后续 `input_json_delta` 碎片拼在一起,累积成 `{}{"path":"a.txt"}`。Jackson 的
`readTree` 对此**不报错** —— 它读出首个 `{}` 就停,静默忽略尾随内容。

它能一路绿灯,是因为 `input_json_delta` / `thinking_delta` 在测试里出现 **0 次**:
已有的 82 处 `"tool_use"` 断言全在**下游**(AgentLoop 直接构造对象喂进去),
从没走过**上游**那条"解析成 ContentBlock"的装配路径。

所以判断盲区不要看类的覆盖率百分比,要看**装配点的协议字面量在测试里是否出现过**。

#### 同族的另一种:用例写了,但它不会红(R546)

上面的缺陷靠夹具补上了。但夹具式断言本身也可能是安慰剂 —— R546 给“流帧缺 `index`
不得归到 block 0”配了一条端到端用例,做变异验证时**它怎么破坏实现都不红**:
因为 Jackson 会“取第一个 JSON 值 + 忽略尾随内容”,把被污染与未污染掩盖成同一形状。
改法是下沉一层直接钉 `requireIndex` 的语义(缺/非数字 ⇒ -1),变异当场红。
**新写用例时先问一句:它凭什么会红?** 答不上来就换成能区分对错的形状,或下沉到语义层。

#### 现在由测试守住的四条纪律(R546)

`SingleExitDisciplineTest` 按行扫描 `src/main`(注释行不计),命中即 `mvn test` 失败:
禁止 `writeValue(...toFile())` 与固定 `.tmp`(走 `PathSafety`),禁止展示/发送用裸 `substring`
截断(走 `TruncateService.safeCut`/`safeTail`),禁止 `Charset.defaultCharset()`(走 `ShellRunner.outputCharset()`)。
它首跑就扫出 5 处存量漏网 —— 完整背景与取舍见 [notes/449](docs/notes/449-单一出口纪律与假保护用例.md),
出口清单写在 [开发指南 §4.6](docs/开发指南.md)。
反过来说:类名 0 引用不等于缺陷 —— 需区分直接调用与行为被间接覆盖
(`EventStreamGuard`、`Transports` 经核查均无问题)。排查方法与结论见
[docs/code-review-2026-09-30.md](docs/code-review-2026-09-30.md) 阶段 6。

### 项目内容信任门

仓库随附内容分为"可执行"与"提示词"两类,现在都需显式信任(全局层始终不受门控):

| 类别 | 项目里的东西 | 是否需显式信任 |
|---|---|---|
| **可执行** | `settings.json` 的 `hooks` | ✅ `/trust-hooks` |
| **可执行** | `.mcp.json` 的 `mcpServers` | ✅ `/trust-mcp` |
| **可执行** | `settings.json` 的 `permissions.allow` | ✅ 交互选 `p` 永久允许时自动登记台账放行;headless 可用 `JCC_TRUST_PROJECT_HOOKS=1`(`SettingsManager`) |
| **提示词** | `.jclaudecode/skills/*/SKILL.md` 的**名称与描述** | ✅ `/trust-prompts`(逐文件指纹) |
| **提示词** | `.jclaudecode/commands/*.md` 的**正文** | ✅ `/trust-prompts`(逐文件指纹) |
| **提示词** | 项目根与子目录 `JCC.md` | ✅ `/trust-prompts`(逐文件指纹) |
| **提示词** | `.jclaudecode/agents/*.md`、项目 `settings.json` 的 `systemAppend` | ✅ `/trust-prompts`(逐文件指纹) |

**第 67 批硬信任门**:未授权的项目提示词文件在加载期逐个跳过(不进入系统提示、不展开为命令、
不注入子代理角色、不回退覆盖全局 `systemAppend`);同一项目可以逐文件授权,任一文件内容改动后
仅该文件指纹失效、需重新 `/trust-prompts confirm`。两步制:`/trust-prompts` 只预览文件清单与指纹
(不写台账),`/trust-prompts confirm` 才落账;TUI 拒绝盲 confirm。非交互场景可设
`JCC_TRUST_PROJECT_PROMPTS=1`;`/doctor` 会标出未信任而跳过的项目提示词数量。
`/trust-hooks`、`/trust-mcp` 与 `/trust-prompts` 共用 `<JCC_HOME>/.jclaudecode/trust.json` 台账
(`-Djcc.trust.file` 可迁移)。第 62 批的系统提示词「内容信任边界」声明继续保留,作为纵深防御。

> 曾经存在、**已修复**的限制(供对照,勿再上报):输入框丢弃 emoji、粘贴 emoji 变乱码、
> Bash 只读命令不校验符号链接、旧设置被新模板遮蔽、未知斜杠命令被当普通消息发给模型。
> 详见 `docs/code-review-2026-09-30.md`。

---

## 核心功能

### 14 个内置工具

| 工具 | 说明 | 关键参数 |
|---|---|---|
| `Bash` | 执行 shell 命令 | `command`(必需), `timeout`(默认 120s, 上限 600s), `background`(true=后台:立即返回任务号+日志路径,不受 timeout 约束) |
| `Read` | 读文件/列目录 | `file_path`(必需), `offset`, `limit` |
| `Edit` | 精确替换文件内容 | `file_path`, `old_string`, `new_string` |
| `Write` | 新建/覆盖文件 | `file_path`, `content` |
| `Glob` | 按模式查找文件 | `pattern`(必需), `path` |
| `Grep` | 正则搜索文件内容 | `pattern`(必需), `path`, `max_results` |
| `RepoMap` | 仓库结构图(按最后修改时间排序;整文件粒度截断,首个文件块必留) | `path`(默认 "."), `max_tokens`(默认 1024,上限 8192;超出则截断并标注) |
| `memory` | 长期记忆读写 | `action`(read/append), `scope`(project/global), `content` |
| `Todo` | 任务清单维护(add/update/list/remove;三态 pending/in_progress/completed) | `action`(必需), `text`, `id`, `status` |
| `WebFetch` | 抓取网页转纯文本(剥脚本/样式/标签;出网默认需确认;环回/内网/元数据端点默认拒绝,重定向逐跳复检) | `url`(必需), `maxChars`(默认 20000,上限 100000) |
| `WebSearch` | 网页搜索(免 key 默认 DuckDuckGo;`JCC_WEBSEARCH_BASE_URL` 可换自建端点;出网默认需确认) | `query`(必需) |
| `task` | 派发只读子代理子任务 | `prompt`(必需), `subagent`(角色名,默认 `explore`) |
| `goal` | /goal 持续执行的模型侧检查工具(注册于 goal 模式激活时、终态移除);模型用于查询状态、声明达成(触发客观校验)或声明阻塞 | `action`(必需: get/complete/blocked) |
| `ToolSearch` | 搜索工具能力 | `query`(必需) |

`memory` 与 `ToolSearch` 由内置注册表提供;`task` 在 provider 就绪后、`Todo` 在 registry 建好后按需注册。
后台任务输出落 `.jclaudecode/tasks/<编号>/output.log`,用户用 `/tasks` 查看状态与日志路径。

**并行执行**:单轮多个只读工具自动虚拟线程并发,写工具串行,结果按原顺序回填。

### 扩展机制

三层文件约定,全局目录 `<JCC_HOME|家目录>/.jclaudecode/`,项目级目录 `<项目>/.jclaudecode/`(**同名项目级覆盖全局**):

| 能力 | 路径 | 效果 |
|---|---|---|
| 技能 | `skills/<名>/SKILL.md` | frontmatter 写 `name`/`description`;清单注入系统提示词,正文由模型按需 Read |
| 自定义命令 | `commands/<名>.md` | 正文即提示词模板;输入 `/<名> [args]` 展开为用户消息。正文含 `$ARGUMENTS`(全部参数)或 `$1..$9`(按空白分词的第 n 个)时做替换;**不含占位符时行为与旧版逐字一致**(参数仍拼在正文尾部) |
| 子代理角色 | `agents/<名>.md` | frontmatter 写 `description`,正文即该角色的追加指令;经 `task` 工具的 `subagent` 参数选用。另有 `tools`(白名单)/`disallowedTools`(黑名单,与白名单正交、冲突时黑名单优先,两者都只能收窄,/`hidden`(可用但不出现在提示词清单里)/`model`(该角色单独用某个模型,不写则跟随主模型)/`enabled: false`(停用:不进清单也不可派发,文件保留) |

**项目约定文件 JCC.md**(notes/366,分层常驻约定,与 memory/skills 互补):

| 层 | 路径 | 加载时机 |
|---|---|---|
| 全局 | `~/.jclaudecode/JCC.md` | 会话启动即注入(个人偏好,跨项目) |
| 项目根 | `<项目>/JCC.md` | 会话启动即注入(团队约定,随仓库走) |
| 子目录 | `<项目>/<子目录>/JCC.md` | **按需**:模型 Read 该目录下文件时注入,一次会话只注入一次 |

单文件截断 4000 字符(超限标注并指路 Read 全文);冲突时项目级覆盖全局级。
与 memory 的分工:JCC.md 是**声明式**约定("这个项目怎么干活"),memory 是模型**主动**读写的沉淀。

子代理角色示例:

```markdown
---
description: 严格的代码审查员,只挑错不夸奖
---
你是严格的代码审查员。逐条列出问题(文件:行号 + 原因 + 建议),不确定的标"待确认",
不要给正面评价,不要改代码。
```

```bash
# 之后模型可用 task 工具派发:
#   task(subagent="reviewer", prompt="审查 PermissionGate 的绕过风险")
```

解析容错:目录缺失/文件损坏一律跳过,不影响启动。自定义角色**只改提示词不改能力**——
子代理的工具集始终静态限定为只读的 Read/Glob/Grep/RepoMap,角色文件无法扩权。

### Hooks 自动化

生命周期 hooks(notes/370;R488 起**六个事件**):配置在 settings.json(`<JCC_HOME|家目录>/.jclaudecode/` 全局 + `<项目>/.jclaudecode/` 项目)的
shell 命令,在 agent 生命周期检查点**必然**触发——模型可能忘,配置了就不会漏。
事件上下文以 JSON 从 stdin 注入(`hook_event_name`/`cwd` 等);`JCC_HOOK_TIMEOUT_MS` 控制单条超时(默认 10s)。

**项目层 hooks 需授权**(R488,供应链防线):`.jclaudecode/settings.json` 随仓库分发,
其中的 hooks 是"启动即执行的任意命令"——所以项目层默认**不执行**,直到用户通过
**两步制授权**(R493):先执行 `/trust-hooks` **预览**该文件 hooks 段原文与指纹(此时
**不写台账**),确认可信后再执行 `/trust-hooks confirm` 把指纹登记进
`<JCC_HOME>/.jclaudecode/trust.json`;改动 hooks 段后指纹变化,需重新 confirm。
非交互场景可设 `JCC_TRUST_PROJECT_HOOKS=1` 显式信任。**全局层不受门控**(用户自己机器上的文件)。
`/doctor` 会显示"项目层 hooks 未信任已跳过";台账位置可用 `-Djcc.trust.file` 迁移。

### MCP 服务器

MCP 配置沿用生态通用的 `<项目>/.mcp.json`(stdio 子进程 / Streamable HTTP)。
**项目层 MCP 需授权**(R489,与 hooks 同一本台账、同一个形状的问题):stdio 形态是
"启动时拉起的子进程",仓库作者写的命令会在你 `cd` 进来启动 jcc 的瞬间执行——
所以未授权的 server **不启动**,直到用户经**两步制授权**(R493):`/trust-mcp` 预览
`mcpServers` 段原文(不落账),`/trust-mcp confirm` 登记指纹。
改动后需重新 confirm;非交互场景可设 `JCC_TRUST_PROJECT_MCP=1`。
`/doctor` 会显示"声明 N 个,全部未授权已跳过启动"。

**子进程环境会净化**(R489):`ProcessBuilder` 默认继承整个父环境,不可信 server 因此能读到
`ANTHROPIC_API_KEY` 等凭据。现在按变量名剥除机密(`*API_KEY`/`*TOKEN`/`*SECRET`/
`*PASSWORD`/`CREDENTIAL`/`*PRIVATE_KEY`/`*ACCESS_KEY`/`AUTH_TOKEN` 与 `JCC_*`),
启动时打印被剥除的**变量名**(不打印值)。确有 server 需要某个变量时,用
`JCC_MCP_PASS_ENV=GITHUB_TOKEN,SOME_KEY` 显式放行。

| 事件 | 时机 | 裁决语义 |
|---|---|---|
| `PreToolUse` | 工具执行前(权限裁决之后) | **exit 2 = 阻断**(stderr 一行作为理由回给模型);其它退出码 = 警告放行 |
| `PostToolUse` | 工具执行后(无论成败) | 退出码无裁决语义,非零仅告警 |
| `Stop` | 一轮对话收口(含 max_turns/预算熔断) | 同上 |

配置示例:

```json
{
  "hooks": {
    "PreToolUse":  [{ "matcher": "Read", "command": "node guard.js" }],
    "PostToolUse": [{ "matcher": "Edit|Write", "command": "npm run lint" }],
    "Stop":        [{ "matcher": "", "command": "echo 记得跑测试" }]
  }
}
```

三条典型配方:**加限制**(PreToolUse 校验后 exit 2,如禁读 .env)/ **做副作用**(PostToolUse
自动 lint)/ **收口提醒**(Stop 提醒跑测试)。两条硬边界:hooks **只能加限制**——排在权限裁决
之后,永远不能放行权限门该拦的操作;PostToolUse **不能反悔**已落盘的工具结果。
matcher 为正则全串匹配工具名,空串匹配全部;hook 崩溃/超时只告警,绝不炸主循环。

### MCP 集成

jClaudeCode 支持完整的 MCP (Model Context Protocol) 集成:

```json
// .mcp.json
{
  "mcpServers": {
    "github": {
      "command": "npx",
      "args": ["@modelcontextprotocol/server-github"]
    },
    "filesystem": {
      "url": "http://localhost:8080/mcp",
      "headers": {"Authorization": "Bearer xxx"}
    }
  }
}
```

**OAuth 认证**(notes/174):受保护端点返回 401 时可触发 OAuth 授权流——自动起 localhost 回调收 code → 换取 token → 自动附加 Bearer 头;token 过期时用 refresh_token 静默刷新。

**支持的传输**:
- **stdio**:进程标准输入/输出通信
- **Streamable HTTP**(新):POST SSE 流,内插发通知容忍
- **HTTP+SSE**(旧):探测自动降级

**支持的 MCP 功能**:
- ✅ Tools — 工具调用(自动包装为本地工具)
- ✅ Resources — 资源读取(包装为只读工具)
- ✅ Prompts — 提示词消费(包装为工具)

**MCP 配置**:放在项目根目录 `.mcp.json`,`/init` 可生成模板。

### 会话管理

**自动持久化**:每条消息先落盘 JSONL:
```
<JCC_HOME|家目录>/.jcc/projects/<项目键>/<会话>.jsonl
```
**项目键 = 可读前缀 + 绝对路径 SHA-256 前 16 位**(notes/380),例 `D:/项目/甲` →
`D_____-8a3bfb34f9e9b1a1`。旧规则把非 ASCII 字符逐字符替换成下划线,会让
`D:/项目/甲` 与 `D:/项目/乙` 落到同一目录(会话互相污染、`--resume` 可能恢复错会话);
新键带哈希尾缀后不再碰撞。**旧目录只读不迁**:升级后历史会话仍能被 `--continue`/`--resume` 找到。

**恢复会话**:
```bash
java -jar target/jcc.jar --resume <会话ID或路径>
```

输出格式: `[恢复] path: N 条消息(M 次压缩) 会话龄: D 天`

**自动分段提示**:当会话记录数超过阈值(`JCC_SESSION_MAX_LINES`, 默认 500),自动提示:
```
[会话已达 501 条记录(阈值 500),建议 /compact 压缩上下文]
```

**旧会话提示**:超过 `JCC_SESSION_OLD_DAYS`(默认 30)天的会话,恢复时提示:
```
[提示] 该会话较旧(超过 31 天),建议 /compact 或新建会话
```

### 自动压缩

上下文超窗时自动触发压缩(微压缩→全量 LLM 总结):

```
[已压缩] 1234 → 567 token(省 54%)
  前: 实现了 MCP HTTP 传输和 SSE 降级...
  后: 项目已实现 MCP 全传输(新旧两种 HTTP 模式)...
```

手动触发:`/compact`

### 全屏 TUI

真机 tty 下默认全屏 TUI:
- **快捷键**:↑↓/PgUp/PgDn 滚动, Ctrl+L 重绘;空闲时 ESC 退出,运行中 ESC 取消当前轮(输入文本即插话)
- **权限弹窗**:工具调用时弹出审批界面
- **主题切换**:`/theme [plain|default]` 切换配色,持久化到 `<项目>/.jclaudecode/settings.json`(重启保持;REPL 里也可执行,设置后 TUI 生效)
- **降级**:`JCC_TUI=0` 或非 tty 自动回退区块 CLI

---

## 配置参考

### 环境变量

> **完整权威清单见 [`docs/notes/41-env清单.md`](docs/notes/41-env清单.md) 的「当前权威清单」**
> (含全部变量的读取位置 file:line 与默认值,由 `EnvVarDocDisciplineTest` 与源码双向校验);
> 本表只列常用项速查,**不再自称完整**,如有出入以权威清单为准。

| 变量 | 说明 | 默认值 |
|---|---|---|
| `ANTHROPIC_API_KEY` | Anthropic API Key | (必填) |
| `OPENAI_API_KEY` | OpenAI API Key | (必填, provider=openai 时) |
| `OPENAI_BASE_URL` | OpenAI 兼容端点 URL | — |
| `ANTHROPIC_BASE_URL` | Anthropic 自定义端点(中转/代理网关;兼容主机根/含 /v1/完整 /messages 三种写法) | 官方 `https://api.anthropic.com/v1/messages` |
| `OPENAI_MODEL` | OpenAI 模型名 | — |
| `JCC_PROVIDER` | 供应商: `anthropic` / `openai` | `anthropic` |
| `JCC_MODEL` | 中立默认模型名(优先于各家 `*_MODEL`;`--model` 再覆盖它) | (各家内置默认) |
| `JCC_HOME` | 配置与数据根(默认 `user.home`):`<JCC_HOME>/.jclaudecode` 放配置与扩展,`<JCC_HOME>/.jcc` 放会话与历史 | `user.home` |
| `JCC_CONTEXT_LIMIT` | 上下文上限 token | 200000 |
| `JCC_AUTO_COMPACT_BUFFER` | 压缩安全垫 token | 20000 |
| `JCC_BASH_DEFAULT_TIMEOUT_MS` | Bash 默认超时 | 120000 |
| `JCC_BASH_MAX_TIMEOUT_MS` | Bash 超时上限 | 600000 |
| `JCC_HTTP_PROXY` / `JCC_HTTPS_PROXY` | 出网代理(兼容 `http_proxy`/`HTTPS_PROXY`;未配置的 scheme 回落 JVM 默认) | 未设置(回落 JVM 默认) |
| `JCC_NO_PROXY` | 代理白名单(逗号分隔;支持 `主机名`/`.域后缀`/`*`) | 未设置 |
| `JCC_API_CONNECT_TIMEOUT_MS` | LLM 建连超时 | 30000 |
| `JCC_API_RESPONSE_TIMEOUT_MS` | LLM 等响应头超时 | 600000 |
| `JCC_API_IDLE_TIMEOUT_MS` | SSE / 网页抓取 / MCP HTTP POST / OAuth·模型列表 响应体最长无数据时间(0=关闭看门狗) | 120000 |
| `JCC_MCP_STDIO_TIMEOUT_MS` | MCP stdio 读一行超时(0=不限) | 120000 |
| `JCC_PRICE_INPUT_PER_MTOK` / `JCC_PRICE_OUTPUT_PER_MTOK` | 单价(美元/百万 token),用于 `/usage` 与预算 | 未设置(不报金额) |
| `JCC_PROMPT_CACHE` | Anthropic 提示词缓存断点(system+tools+对话末块三断点;缓存命中 0.1×/写入 1.25× 计费,见 `/usage`) | 未设置(关闭;官方端点建议设 1) |
| `JCC_HOOK_TIMEOUT_MS` | 单条生命周期 hook 的超时(超时强杀按非零处理) | 10000 |
| `JCC_MAX_BUDGET_USD` | 本会话成本上限,超限即停(退出码 4) | 未设置(不限制) |
| `JCC_REASONING_EFFORT` | 推理强度 `minimal\|low\|medium\|high`(OpenAI → reasoning_effort;Anthropic → thinking 预算) | 未设置(不发送) |
| `JCC_ANTHROPIC_THINKING` | 强制开/关 Anthropic 扩展思考(覆盖按模型名的启发式判断) | 未设置(按命名判断) |
| `JCC_OPENAI_TOKEN_FIELD` | 强制输出上限字段名(方言逃生口) | 按模型自动判定 |
| `JCC_OPENAI_INCLUDE_USAGE` | 流式 usage 上报:官方端点默认开,自建网关需设 `1` | 仅官方端点 |
| `JCC_MAX_DIRECT_TOOLS` | 工具直发上限(超出用 ToolSearch) | 50 |
| `JCC_TUI` | TUI 模式: 1=全屏 / 0=区块 | 1 |
| `JCC_ANSI` | ANSI 颜色: 1=启用 / 0=禁用 | 1 |
| `JCC_SESSION_OLD_DAYS` | 旧会话天数阈值 | 30 |
| `JCC_SESSION_MAX_LINES` | 会话记录数阈值(触发压缩提示) | 500 |
| `JCC_MCP_GET_STREAM` | MCP GET 下行流: 1=开 / 0=关 | 1 |
| `ANTHROPIC_MODEL` | Anthropic 模型名(`--model` 可覆盖) | `claude-sonnet-4-6` |
| `JCC_COMPACT_KEEP_TOKENS` | 压缩保留尾段预算 token | 8000 |
| `JCC_COMPACT_SUMMARY_TOKENS` | LLM 总结输出上限 token | 4096 |
| `JCC_AUDIT` | 权限审计日志开关: 0=关 | 开(默认记录) |
| `JCC_AUDIT_GZIP` | 审计日志轮转 gzip: 1=开 | 关 |
| `JCC_CHECKPOINT_KEEP` | 检查点留存数 | 20 |
| `JCC_HTTP_TOKEN` | `--serve` 必填；`POST /run` 需要 Bearer 令牌，`GET /health` 免鉴权 | 未设置或为空白时拒绝启动，退出码 2，不创建会话 |
| `JCC_MCP_PASS_ENV` | MCP 子进程显式放行的机密变量名(逗号分隔) | 未设置(全部剥除) |
| `JCC_THEME` | TUI 主题: plain / default | default |
| `JCC_TRUST_PROJECT_HOOKS` | 非交互信任项目 hooks: 1=信任 | 未设置(不信任) |
| `JCC_TRUST_PROJECT_MCP` | 非交互信任项目 MCP: 1=信任 | 未设置(不信任) |
| `JCC_TRUST_PROJECT_PROMPTS` | 非交互信任项目提示词(JCC.md/skills/commands/agents/systemAppend): 1=信任 | 未设置(不信任) |
| `JCC_WEBFETCH_ALLOW_PRIVATE` | 允许 WebFetch 抓环回/私网: 1=允许 | 关(拒绝) |
| `JCC_WEBSEARCH_BASE_URL` | WebSearch 自建端点 | DuckDuckGo |
| `JCC_GOAL_VALIDATE_CMD` | goal 模式客观验证命令 | 未设置(noop) |
| `NO_COLOR` | 标准无色变量(跨工具约定) | 未设置(有色) |

完整模板见 [`.env.example`](.env.example)。

### 项目配置

**`.jclaudecode/settings.json`**:
```json
{
  "permissions": {
    "deny": ["Bash(rm -rf *)"],
    "allow": ["Bash(git commit*)"]
  },
  "systemAppend": "你可以用中文回复,除非用户指定英文。"
}
```

**`.mcp.json`**:
```json
{
  "mcpServers": {
    "github": {
      "command": "npx",
      "args": ["@modelcontextprotocol/server-github"]
    }
  }
}
```

### 退出码

| 退出码 | 含义 |
|---|---|
| 0 | 成功(含 `-h/--help`) |
| 1 | 运行期错误:会话创建/落盘失败、恢复会话失败、交互循环 `IOException`、重试耗尽 |
| 2 | 命令行参数错误(未知参数/缺值/provider 构建失败如密钥缺失);headless 模式下另含命中 `max_turns` 上限(便于 CI 区分"没跑完"与"跑失败") |
| 4 | 预算超限(`JCC_MAX_BUDGET_USD`,headless) |
| 5 | `--json-schema` 结构化输出校验不合规(headless) |
| 130 | 被 `InterruptedException` 中断(128+SIGINT 惯例) |

> 注意:126/127/137/255 是 **shell/SSH 的退出码惯例**,由命令本身产生;
> jcc 进程自身不产生这些码——`Bash` 工具里命令的退出码只会出现在工具结果文本中
> (如 `exit 2 (命令退出)`),不会成为 jcc 的进程退出码。

---

## 架构概览

```
┌─────────────────────────────────────────────┐
│  Main.java → Cli.java                       │
│  (入口 → CLI 解析 → 交互/headless/resume)    │
├─────────────────────────────────────────────┤
│  AgentLoop                                   │
│  (主循环: LLM 调用 → 工具执行 → 权限裁决)      │
│  + 并行执行(只读并发/写串行)                    │
│  + 自动压缩(微压缩 → 全量 LLM 总结)           │
├─────────────────────────────────────────────┤
│  ChatProvider ← Anthropic / OpenAI Adapter   │
│  (LLM 接口抽象 + WithRetry 重试)              │
├─────────────────────────────────────────────┤
│  14 Tools: Bash/Read/Edit/Write/Glob/Grep/    │
│  RepoMap/memory/task/ToolSearch + MCP 包装    │
├─────────────────────────────────────────────┤
│  MCP: McpClient + Transport(stdio/HTTP/SSE) │
│  (握手 + tools/resources/prompts 消费)        │
├─────────────────────────────────────────────┤
│  Session: JSONL 持久化 + 原子写入              │
├─────────────────────────────────────────────┤
│  TUI: Fullscreen(JLine3) / BlockUI           │
└─────────────────────────────────────────────┘
```

更详细的分层说明、数据流与关键不变量见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)。

---

## 文档导航

| 文档 | 说明 |
|---|---|
| [docs/README.md](docs/README.md) | **文档分层导航**（当前权威 / 迭代记录快照 / 专题笔记三层入口与维护规则） |
| [CHANGELOG.md](CHANGELOG.md) | 版本更新日志（按 tag 汇总） |
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | 架构总览:分层、数据流、并发模型、不变量 |
| [docs/srs.md](docs/srs.md) | SRS 需求规格说明书(功能需求 + 非功能需求) |
| [docs/开发指南.md](docs/开发指南.md) | 开发者手册:构建/测试/扩展教程 |
| [docs/design/](docs/design/) | ADR 设计决策记录(001~013,共 12 篇,缺 005) |
| [docs/notes/](docs/notes/) | 学习笔记(00~450,共 430 篇) |
| [docs/工程记录-迭代过程.md](docs/工程记录-迭代过程.md) | 迭代过程完整记录 |
| [docs/code-review-2026-11-14-批次1-挂账核实与修复.md](docs/code-review-2026-11-14-批次1-挂账核实与修复.md) | 分期分批审查 · 批次1:挂账核实与修复 |
| [docs/code-review-2026-11-14-批次2-并发与生命周期.md](docs/code-review-2026-11-14-批次2-并发与生命周期.md) | 分期分批审查 · 批次2:并发与生命周期 |
| [docs/code-review-2026-11-14-批次3-协议数据面与根治可行性.md](docs/code-review-2026-11-14-批次3-协议数据面与根治可行性.md) | 分期分批审查 · 批次3:协议数据面与 P0/P1 根治可行性 |
| [docs/code-review-2026-11-14-批次4-文档口径与决策收口.md](docs/code-review-2026-11-14-批次4-文档口径与决策收口.md) | 批次4:文档口径与决策收口 |
| [docs/code-review-2026-11-15-批次5-挂账清零与纪律固化.md](docs/code-review-2026-11-15-批次5-挂账清零与纪律固化.md) | 批次5:挂账清零与纪律固化 |
| [docs/code-review-2026-11-15-批次6-Hooks外层注入.md](docs/code-review-2026-11-15-批次6-Hooks外层注入.md) | 批次6:Hooks 外层注入专项 |
| [docs/code-review-2026-11-15-批次7-交接复核.md](docs/code-review-2026-11-15-批次7-交接复核.md) | 批次7:rawPost 限流 + 会话级 Hooks 上移(含两路独立复核附录) |
| [docs/code-review-2026-11-15-批次8-有界读取收口与并发生命周期.md](docs/code-review-2026-11-15-批次8-有界读取收口与并发生命周期.md) | 批次8:有界读取统一出口与并发生命周期 |
| [docs/code-review-2026-11-15-批次8-专家复核.md](docs/code-review-2026-11-15-批次8-专家复核.md) | 批次8:专家对抗式独立复核 |
| [docs/code-review-2026-12-16-批次9-收尾提交复核与口径校准.md](docs/code-review-2026-12-16-批次9-收尾提交复核与口径校准.md) | 批次9:2026-11-27 收尾提交复核 + 口径校准 + 测试补强 |
| [docs/code-review-2026-12-16-批次10-ProcessTree回退分支可测化.md](docs/code-review-2026-12-16-批次10-ProcessTree回退分支可测化.md) | 批次10(微批):§2.19 taskkill 失败回退分支可测化 |
| [docs/code-review-2026-12-16-批次11-provider取消盲区三窗口收口.md](docs/code-review-2026-12-16-批次11-provider取消盲区三窗口收口.md) | 批次11:§1.2 provider 相位 ESC 取消盲区（a/b/c 三窗口）收口 |
| [docs/code-review-2026-12-16-批次12-provider错误响应体读取盲区.md](docs/code-review-2026-12-16-批次12-provider错误响应体读取盲区.md) | 批次12:provider 错误响应体读取的空闲 / 取消盲区（§2.21） |
| [docs/code-review-2026-12-16-批次13-剩余ofString调用点响应体时间界收口.md](docs/code-review-2026-12-16-批次13-剩余ofString调用点响应体时间界收口.md) | 批次13:剩余 `ofString` 调用点的响应体时间界收口（§2.22） |
| [docs/code-review-2026-12-16-批次14-子进程输出抽干统一收口.md](docs/code-review-2026-12-16-批次14-子进程输出抽干统一收口.md) | 批次14:子进程输出抽干统一收口（增量解码 + 有界捕获，§2.23） |
| [docs/code-review-2026-12-16-批次15-InputHistory无上限与净化收口.md](docs/code-review-2026-12-16-批次15-InputHistory无上限与净化收口.md) | 批次15:`InputHistory` 无上限 / 整读 / 不净化 / 权限收口（§2.24） |
| [docs/code-review-2026-12-16-批次16-Session摘要列表去副作用与去整读.md](docs/code-review-2026-12-16-批次16-Session摘要列表去副作用与去整读.md) | 批次16:`Session.summaryLine` 列表路径去副作用 / 去整读（§2.25） |
| [docs/code-review-2026-12-16-批次17-§5.5口径校准与Doctor注入化.md](docs/code-review-2026-12-16-批次17-§5.5口径校准与Doctor注入化.md) | 批次17:§5.5 口径校准 + `Doctor.hooksCheck` 注入化（§2.26） |
| [docs/code-review-2026-12-16-批次18-8.4close有界超时兜底.md](docs/code-review-2026-12-16-批次18-8.4close有界超时兜底.md) | 批次18:8.4 `close()` 有界超时兜底（§1.1 / §3.3 决策②） |
| [docs/code-review-2026-12-16-批次19-代理语义决策②未配置scheme回落JVM默认.md](docs/code-review-2026-12-16-批次19-代理语义决策②未配置scheme回落JVM默认.md) | 批次19:§3.2 代理语义决策②——未配置 scheme 回落 JVM 默认 |
| [docs/code-review-2026-12-16-批次20-斜杠命令测试基建与逐命令矩阵.md](docs/code-review-2026-12-16-批次20-斜杠命令测试基建与逐命令矩阵.md) | 批次20:§5.5 测试基建——伪断言行为化 + 逐命令矩阵 |
| [docs/code-review-2026-12-16-批次21-文本前缀有界读取收口.md](docs/code-review-2026-12-16-批次21-文本前缀有界读取收口.md) | 批次21:AtMention / ProjectContext 文本前缀有界读取收口（§2.27） |
| [docs/code-review-2026-12-16-批次22-resume路径解析与展示健壮性.md](docs/code-review-2026-12-16-批次22-resume路径解析与展示健壮性.md) | 批次22:`--resume` 相对路径 / 跨盘符 / 非法字符健壮性（§2.28） |
| [docs/code-review-2026-12-17-批次23-剩余挂账决策收口.md](docs/code-review-2026-12-17-批次23-剩余挂账决策收口.md) | 批次23:§2.4 / §2.6 `pollPush` / §2.8 剩余挂账决策收口 |
| [docs/code-review-2026-12-17-批次24-CLI路径参数非法字符健壮性.md](docs/code-review-2026-12-17-批次24-CLI路径参数非法字符健壮性.md) | 批次24:CLI 路径参数非法字符健壮性——`--system-prompt` / `--json-schema` / `/export`（§2.29） |
| [docs/code-review-2026-12-17-批次25-diff当前文件超大跳过整读.md](docs/code-review-2026-12-17-批次25-diff当前文件超大跳过整读.md) | 批次25:`/diff` 当前文件超 10MB 跳过整读（§2.30） |
| [docs/改进记录-2026-12-17-发布后质量收口与serve优雅停机.md](docs/改进记录-2026-12-17-发布后质量收口与serve优雅停机.md) | 第26批:发布后文档/告警收口 + `--serve` 优雅停机 + CHANGELOG/Wrapper 校验 |
| [docs/改进记录-2026-12-17-批次27-斜杠命令路由单一来源.md](docs/改进记录-2026-12-17-批次27-斜杠命令路由单一来源.md) | 第27批:§2.8 第一阶段——斜杠命令路由/别名/参数边界单一来源 |
| [docs/改进记录-2026-12-17-批次28-测试覆盖补强WebSearch与OpenAI协议契约.md](docs/改进记录-2026-12-17-批次28-测试覆盖补强WebSearch与OpenAI协议契约.md) | 第28批:测试覆盖补强——WebSearch 91.8% / OpenAI 协议契约 93.3% |
| [docs/改进记录-2026-12-17-批次29-定向变异测试与存活点补强.md](docs/改进记录-2026-12-17-批次29-定向变异测试与存活点补强.md) | 第29批:定向 PIT 变异验证——WebSearch 82% / OpenAI 87%（强度 89%） |
| [docs/改进记录-2026-12-17-批次30-CancellableHttp直测补齐与变异验证.md](docs/改进记录-2026-12-17-批次30-CancellableHttp直测补齐与变异验证.md) | 第30批:CancellableHttp 直测补齐——覆盖率 98.9%，定向 PIT 11/11 detected（存活 0） |
| [docs/改进记录-2026-12-17-批次31-OAuthTokenManager与McpResourceTool测试洼地补齐.md](docs/改进记录-2026-12-17-批次31-OAuthTokenManager与McpResourceTool测试洼地补齐.md) | 第31批:OAuth 刷新/MCP 资源工具补测——覆盖率均达 100%，PIT 94% / 100% |
| [docs/改进记录-2026-12-17-批次32-Providers环境解析接缝与测试补强.md](docs/改进记录-2026-12-17-批次32-Providers环境解析接缝与测试补强.md) | 第32批:Providers 环境解析纯函数接缝——覆盖率 86.9%，定向 PIT 94% |
| [docs/改进记录-2026-12-17-批次33-WebFetchTool契约与边界补测.md](docs/改进记录-2026-12-17-批次33-WebFetchTool契约与边界补测.md) | 第33批:WebFetch 契约与边界补测——覆盖率 92.3%，定向 PIT 85% |
| [docs/改进记录-2026-12-17-批次34-McpTool与McpPromptTool补测.md](docs/改进记录-2026-12-17-批次34-McpTool与McpPromptTool补测.md) | 第34批:MCP 适配层补测——McpTool 94.5% / McpPromptTool 100%，PIT 94% / 86% |
| [docs/改进记录-2026-12-17-批次35-Tui与Keys边界补测.md](docs/改进记录-2026-12-17-批次35-Tui与Keys边界补测.md) | 第35批:TUI 状态行与按键解析边界——Keys PIT 98%，Tui 状态行空白段修复 |
| [docs/改进记录-2026-12-17-批次36-Glob与Read契约边界补测.md](docs/改进记录-2026-12-17-批次36-Glob与Read契约边界补测.md) | 第36批:Glob/Read 契约与边界补测——Read 99.3%，Glob PIT 89% |
| [docs/改进记录-2026-12-17-批次37-Doctor自检契约边界补测.md](docs/改进记录-2026-12-17-批次37-Doctor自检契约边界补测.md) | 第37批:Doctor 自检契约与边界补测——覆盖率 93.7%，PIT 93% |
| [docs/改进记录-2026-12-17-批次38-BashTool契约与流捕获边界补测.md](docs/改进记录-2026-12-17-批次38-BashTool契约与流捕获边界补测.md) | 第38批:Bash 契约/预算/流捕获边界——覆盖率 92.0% |
| [docs/改进记录-2026-12-17-批次39-ChangeDiff契约与边界补测.md](docs/改进记录-2026-12-17-批次39-ChangeDiff契约与边界补测.md) | 第39批:ChangeDiff 契约与边界补测——覆盖率 97.1%，PIT 86% |
| [docs/改进记录-2026-12-17-批次40-OAuthFlow契约与边界补测.md](docs/改进记录-2026-12-17-批次40-OAuthFlow契约与边界补测.md) | 第40批:OAuthFlow 契约与边界补测——覆盖率 93.9%，PIT 88% |
| [docs/改进记录-2026-12-17-批次41-文档分层治理与索引.md](docs/改进记录-2026-12-17-批次41-文档分层治理与索引.md) | 第41批:文档分层治理——docs/README.md 三层索引 + 链接存在性纪律测试 |
| [docs/改进记录-2026-12-17-批次42-0.9.0版本发布.md](docs/改进记录-2026-12-17-批次42-0.9.0版本发布.md) | 第42批:0.9.0 版本发布——版本/文档同步、release 构建与 `v0.9.0` tag |
| [docs/改进记录-2026-12-18-批次43-斜杠命令输出槽与共享handler.md](docs/改进记录-2026-12-18-批次43-斜杠命令输出槽与共享handler.md) | 第43批:§2.8 第二阶段——斜杠命令输出槽抽象与 6 条命令共享 handler |
| [docs/改进记录-2026-12-18-批次44-斜杠命令共享handler扩展.md](docs/改进记录-2026-12-18-批次44-斜杠命令共享handler扩展.md) | 第44批:§2.8 第二阶段扩展——再合并 10 条斜杠命令共享 handler |
| [docs/改进记录-2026-12-18-批次45-斜杠命令共享handler续并.md](docs/改进记录-2026-12-18-批次45-斜杠命令共享handler续并.md) | 第45批:§2.8 第三阶段——合并 `/compact` `/status` `/init` 共享 handler |
| [docs/改进记录-2026-12-18-批次46-diff共享handler与tasks参数边界.md](docs/改进记录-2026-12-18-批次46-diff共享handler与tasks参数边界.md) | 第46批:§2.8 第三阶段——`/diff` 共享 handler 与 `/tasks` 参数边界收紧 |
| [docs/改进记录-2026-12-18-批次47-主题与模型列表共享handler.md](docs/改进记录-2026-12-18-批次47-主题与模型列表共享handler.md) | 第47批:§2.8 第三阶段——`/theme` 与 `/models` 共享格式化 |
| [docs/改进记录-2026-12-18-批次48-版本回退单一来源修复.md](docs/改进记录-2026-12-18-批次48-版本回退单一来源修复.md) | 第48批:修复 `Cli.version()` 非打包回退残留 `0.8.0-dev` 常量 |
| [docs/改进记录-2026-12-18-批次49-doctor共享handler.md](docs/改进记录-2026-12-18-批次49-doctor共享handler.md) | 第49批:§2.8 第三阶段——`/doctor` 静态项与参数校验共享 |
| [docs/改进记录-2026-12-18-批次50-plan共享handler.md](docs/改进记录-2026-12-18-批次50-plan共享handler.md) | 第50批:§2.8 第三阶段——`/plan` 共享 handler 与路由注释校准 |
| [docs/改进记录-2026-12-18-批次51-model解析与文案共享.md](docs/改进记录-2026-12-18-批次51-model解析与文案共享.md) | 第51批:§2.8 第三阶段——`/model` 解析与双端文案共享 |
| [docs/改进记录-2026-12-18-批次52-goal校验器与控制分类收口.md](docs/改进记录-2026-12-18-批次52-goal校验器与控制分类收口.md) | 第52批:§2.8 第三阶段——`/goal` 校验器与控制命令分类收口 |
| [docs/改进记录-2026-12-18-批次53-help索引生成收口.md](docs/改进记录-2026-12-18-批次53-help索引生成收口.md) | 第53批:§2.8 第三阶段——`/help` 命令索引生成收口 |
| [docs/改进记录-2026-12-18-批次54-Cli拆分帮助文本外移.md](docs/改进记录-2026-12-18-批次54-Cli拆分帮助文本外移.md) | 第54批:§2.8 收尾——`Cli` 拆分第一步，帮助文本抽到 `CliHelp` |
| [docs/改进记录-2026-12-18-批次55-serve装配外移.md](docs/改进记录-2026-12-18-批次55-serve装配外移.md) | 第55批:§2.8——`Cli` 拆分第二步，`--serve` 装配抽到 `ServeMode` |
| [docs/改进记录-2026-12-19-批次56-会话装配外移与EOL校准.md](docs/改进记录-2026-12-19-批次56-会话装配外移与EOL校准.md) | 第56批:§2.8——`Cli` 拆分第三步，`--resume` 装配抽到 `CliResume` + EOL 校准 |
| [docs/改进记录-2026-12-19-批次57-报告纯函数外移与文件数校准.md](docs/改进记录-2026-12-19-批次57-报告纯函数外移与文件数校准.md) | 第57批:§2.8——doctor/mcp/audit/usage 报告纯函数抽到 `CliReports` + 文件数校准 |
| [docs/改进记录-2026-12-19-批次58-信任与会话报告外移.md](docs/改进记录-2026-12-19-批次58-信任与会话报告外移.md) | 第58批:§2.8——trust/sessions/cleanup 纯函数并入 `CliReports` |
| [docs/改进记录-2026-12-19-批次59-状态主题与历史辅助外移.md](docs/改进记录-2026-12-19-批次59-状态主题与历史辅助外移.md) | 第59批:§2.8——status/theme/mode/history 辅助并入 `CliReports` |
| [docs/改进记录-2026-12-19-批次60-LICENSE选型与GiteeGo流水线改写.md](docs/改进记录-2026-12-19-批次60-LICENSE选型与GiteeGo流水线改写.md) | 第60批:发布治理——MIT LICENSE + Gitee Go 流水线语法改写 |
| [docs/改进记录-2026-12-19-批次61-PIT分片入口与会话包基线刷新.md](docs/改进记录-2026-12-19-批次61-PIT分片入口与会话包基线刷新.md) | 第61批:变异测试——`scripts/pitest.sh` 分片入口 + `session` 包实测 194/110/67% |
| [docs/改进记录-2026-12-19-批次62-提示词内容信任边界声明.md](docs/改进记录-2026-12-19-批次62-提示词内容信任边界声明.md) | 第62批:安全边界——系统提示词追加项目内容信任边界声明 |
| [docs/改进记录-2026-12-19-批次63-切换Apache-2.0许可.md](docs/改进记录-2026-12-19-批次63-切换Apache-2.0许可.md) | 第63批:许可治理——切换 Apache License 2.0 + NOTICE/pom 元数据 |
| [docs/改进记录-2026-12-21-批次64-合入用量持久化账本.md](docs/改进记录-2026-12-21-批次64-合入用量持久化账本.md) | 第64批:用量账本——从远端 spike 分支合入逐调用用量持久化与 /usage --detail/--rebuild |
| [docs/改进记录-2026-12-21-批次65-用量账本复核修正.md](docs/改进记录-2026-12-21-批次65-用量账本复核修正.md) | 第65批:复核修正——usage 时序交织、会话级派生视图、未知 token 单列与 /clear 文案 |
| [docs/改进记录-2026-12-22-批次66-复核补强.md](docs/改进记录-2026-12-22-批次66-复核补强.md) | 第66批:复核补强——旧转写/多次压缩/相对路径边界测试、--detail all 提示与 Javadoc 补全 |
| [docs/改进记录-2026-12-23-批次67-提示词硬信任门.md](docs/改进记录-2026-12-23-批次67-提示词硬信任门.md) | 第67批:提示词硬信任门——项目 JCC.md/skills/commands/agents/systemAppend 逐文件指纹授权与 /trust-prompts |
| [docs/改进记录-2026-12-23-批次68-账本边界与CI路径收口.md](docs/改进记录-2026-12-23-批次68-账本边界与CI路径收口.md) | 第68批:账本边界与 CI 路径收口——sessionId 净化短哈希、孤儿 tool 修复锚点前移与 .workflow 流水线迁正 |
| [docs/改进记录-2026-12-23-批次69-派生视图文件名可写性.md](docs/改进记录-2026-12-23-批次69-派生视图文件名可写性.md) | 第69批:派生视图文件名可写性——超长 sessionId 有界哈希命名与 Windows 保留设备名收口 |
| [docs/改进记录-2026-12-23-批次70-PIT分片基线刷新.md](docs/改进记录-2026-12-23-批次70-PIT分片基线刷新.md) | 第70批:PIT `tool` / `loop` / `session` 分片完整实测——刷新 2649 个变异的可比基线，区分 KILLED / TIMED_OUT，全包未完成不冒充通过 |
| [docs/改进记录-2026-12-25-批次71-改进记录流水线迁入仓库.md](docs/改进记录-2026-12-25-批次71-改进记录流水线迁入仓库.md) | 第71批:`jclaude-batch-doc` 本地流水线、校验同源副本与 23 个 Python 单测迁入 `scripts/jclaude-batch-doc/`，补齐使用说明与 `.secrets/` 忽略 |
| [docs/改进记录-2026-12-25-批次72-OAuthTrigger覆盖补强.md](docs/改进记录-2026-12-25-批次72-OAuthTrigger覆盖补强.md) | 第72批:`OAuthTrigger` 默认超时重载与阻塞中断包装路径补测，类指令覆盖 77.6%→91.0% |
| [docs/改进记录-2026-12-25-批次73-OAuthTrigger满覆盖.md](docs/改进记录-2026-12-25-批次73-OAuthTrigger满覆盖.md) | 第73批:全链路改走三参默认超时重载补齐正常返回路径，`OAuthTrigger` 指令/分支达 100% |
| [docs/改进记录-2026-12-25-批次74-PathSafety定向变异补强.md](docs/改进记录-2026-12-25-批次74-PathSafety定向变异补强.md) | 第74批:`PathSafety` 定向 PIT 补测与只读临时文件清理修复，变异检出 40%→87% |
| [docs/改进记录-2026-12-26-批次75-流水线审查修正与指标对齐.md](docs/改进记录-2026-12-26-批次75-流水线审查修正与指标对齐.md) | 第75批:审查 71~74 批增量，修复流水线密钥日志与重试边界，Python 单测 23→25，对齐当时 2925 例 Java 回归 |
| [第 76 批改进记录](docs/改进记录-2026-12-26-批次76-改进记录发布保护.md) | 复核失败保留旧稿、并发发布保护与重试条件复验 |
| [第 77 批改进记录](docs/改进记录-2026-12-26-批次77-服务启动前校验.md) | `--serve` 缺令牌不创建会话；`scripts/smoke-release.py` 离线检查与未验范围 |
| [docs/OPEN-ITEMS.md](docs/OPEN-ITEMS.md) | **当前挂账单一来源**(待修项 / 待拍板决策 / 已收口) |

---

## 路线图

- **v0.9（当前）**: 0.8.0 后完成发布后质量收口（第 26~77 批）：`--serve` 优雅停机、javac `-Xlint:all` 告警清零、斜杠命令路由单一来源与输出槽/共享 handler 抽象（26 条命令）+ `Cli` 拆分起步（帮助文本、`--serve`、`--resume` 装配与报告/信任/会话/状态纯函数外移）、用量持久化账本（逐调用 `usage` 记录 + `/usage --detail/--rebuild` 会话级派生视图，第 65 批复核修正时序/隔离/未知值、第 66 批复核补强边界测试与提示文案、第 67 批项目提示词硬信任门（JCC.md/skills/commands/agents/systemAppend 逐文件授权）、第 68 批账本边界与 CI 路径收口、第 69 批派生视图文件名可写性收口）、测试/变异补强与文档分层治理（当前 2926 测试 / 89.6% 指令覆盖率）；第 71 批把 `jclaude-batch-doc` 改进记录本地流水线与 23 个 Python 单测迁入 `scripts/jclaude-batch-doc/`；第 72~73 批补 `OAuthTrigger` 默认超时重载、阻塞中断路径与正常返回链路，类覆盖达 100%；第 74 批对 `PathSafety` 做定向 PIT 补强并修复只读临时文件失败残留，变异检出 40%→87%；第 75 批修复改进记录流水线的密钥日志输出与错误重试边界，Python 单测增至 25 例
- **v0.8**: 在 v0.7 全量功能面基础上完成第 1~25 批分期 Code Review（代码技术挂账清零）
- **v0.7**: ✅ 全屏 TUI ✅ GraalVM 原生构建 ✅ MCP(stdio/HTTP,含动态 tools/list_changed) ✅ plan mode ✅ 并行工具执行 ✅ 错误自动重试 ✅ steer 插话 ✅ /rewind 回退 ✅ /goal 持续执行 ✅ task 子代理(串行/并行/自定义角色) ✅ Skills/自定义命令 ✅ 长期记忆 ✅ 模型发现 ✅ 生命周期 hooks(六事件,项目层需 /trust-hooks) ✅ 文件检查点 /restore ✅ 图片输入 ✅ WebSearch/WebFetch ✅ Todo ✅ Bash 后台任务 ✅ 无头三格式 ✅ OAuth state CSRF ✅ 无头三格式+--continue+--json-schema ✅ --serve HTTP SSE
- **后续**: native exe 待真实终端重建(`scripts/release.sh native`) / 打包签名 / 候选池(worktree 隔离、statusline/output-styles、MCP server→client 响应、剪贴板图片) / dogfooding 全链路补验

---

## 许可

本项目采用 Apache License 2.0，详见根目录 [LICENSE](LICENSE) 与 [NOTICE](NOTICE)。第三方依赖遵循各自许可证。
