# jClaudeCode 迭代计划 · 阶段十一 R441~R450(2026-09-12)

> 承接:阶段十(R425~R440,notes/363~377)横向对标吸收收官——G53~G62 落地 9/10,
> 测试 681 全绿,内置工具 12 个,SRS v0.72。本阶段输入是**能力面全量盘点**
> (对 `src/main/java` 逐类扫描,分"命令/参数/环境变量/工具/扩展机制"五类)
> 与**缺口真伪核实**(12 条候选逐条源码取证)。
> 主题:**先核销自身不一致,再补最后的能力面,然后推版本**。
>
> 与阶段十的区别:阶段十是"看别人有什么"(横向对标),本阶段是"看自己哪里不对"
> (内向审计)。对标的价值已在阶段十兑现;继续向外看会开始产出"别人有但我们不需要"
> 的项(如 reactions/workflow 之类平台化特性),收益递减。

## 1. 现状快照(依据:git HEAD 4ae6fbe + 源码扫描)

- **进度**:round 440 · 681 测试全绿(2 skipped 既有) · 355 份笔记(至 377) · **v0.5.0**(pom=VERSION=dist)
- **能力面规模**:斜杠命令 21 个(REPL)/16 个(TUI) · 启动参数 11 个 · 环境变量 38 个 ·
  内置工具 12 个(默认 10 + 按需 2) · 扩展目录 2 套前缀共 14 类约定文件
- **红线不变**:零第三方运行时依赖 + 双 Provider 中立 + 纯终端 + native 兼容
- 本计划每条**均已对当前源码取证**(见 §2 "证据"列),非对标推测
- **提交推送频率受控**:攒到段落里程碑合一次提交再推(用户 2026-09-11 指示)

## 2. 缺口与缺陷清单(经源码核实)

### 2.1 自身不一致/缺陷(优先级最高——"文档说的和代码做的不一样"是一类硬伤)

| 编号 | 问题 | 证据(文件:行) | 影响 |
|---|---|---|---|
| **G63** | **配置根 `JCC_HOME` 断链**:只有 `Skills.homeDir()` 尊重 `JCC_HOME`;`Session.ROOT`/`SettingsManager.globalSettingsFile`/`InputHistory`/`ProjectContext` 全局目录都硬编码 `user.home` | Skills.java:40 · Session.java:75 · SettingsManager.java:99 · InputHistory.java:34 · ProjectContext.java:50 | 用户把 `JCC_HOME` 指到别处后,**只有技能/命令/角色跟着走**,会话、设置、历史仍落原处——"搬家只搬了一半" |
| **G64** | **`JCC_MODEL` 是虚宣传**:帮助文本承诺"默认模型名",源码 0 处读取 | Cli.java:1509(唯一出现处) | 用户按 `--help` 配了不生效,且无任何提示 |
| **G65** | **项目层双前缀并存**:`.jcc/`(settings.json、subagents/)与 `.jclaudecode/`(skills/commands/agents/MEMORY.md/todos/checkpoints/tasks)同时是"项目配置目录" | SettingsManager.java:107 · Cli.java:425,1170 · Fullscreen.java:216,907 vs Skills.java:48,65 · AgentRoles.java:65 · TodoStore.java:66 · Checkpoints.java:40 · BackgroundTasks.java:33 | 用户不知道扩展该放哪;`/init` 只建 `.jcc/` 却要用户往 `.jclaudecode/` 放 skills——**首启体验直接矛盾** |
| **G66** | **会话目录命名把非 ASCII 逐字符替换成下划线**,`D:/项目/甲` 与 `D:/项目/乙` 碰撞到同一目录 | Session.java:41-53(源码自认"已知缺陷,未修") | 中文/日文路径项目**会话互相污染**,`--resume` 可能恢复错会话;中文用户实际高危 |
| **G67** | **REPL/TUI 命令面不对称**:`/usage` `/mode` `/init` `/history` 仅 REPL;`/help` `/theme` 仅 TUI;`/plan` 在 resume 路径不可用 | 见 §2.3 对照表 | 同一产品两个前端两套能力,用户切换后找不到命令 |

### 2.2 能力面缺口(经 grep 确认 0 处实现)

| 编号 | 能力 | 参照 | 价值 | 成本 | 证据 |
|---|---|---|---|---|---|
| **G68** | 环境自检 `/doctor` | Claude Code /doctor | 中高(用户自助排障;把"启动静默降级"变成可见诊断) | 低 | 只有 `/status` 5 行硬编码(Cli.java:1426-1441),无 key/连通/代理/MCP 检查 |
| **G69** | 自定义命令参数占位符 `$ARGUMENTS`/`$1..$9` | Claude Code slash commands | 中(命令模板从"追加尾巴"升级为"可编排") | 低 | Skills.java:193-207 只把 args 拼到正文尾部 |
| **G70** | `UserPromptSubmit` hook | Claude Code hooks | 中(补齐事件集最后一块;插入点成本极低) | 低 | SettingsManager.java:77-91 仅三事件;Cli.java:1139 / Fullscreen.java:1007 是两个现成插入点 |
| **G71** | `/compact` 自定义指令 | Claude Code `/compact <指示>` | 中(压缩可控,能保住关键契约) | 低 | AutoCompactor.java:247 无 instruction 形参;Fullscreen.java:503 收了参数却丢弃 |
| **G72** | `/diff` 会话视角变更预览 | Claude Code /diff | 中高(审查 AI 改动的最低成本入口;与 /restore 互补) | 中 | 无 `/diff`;Checkpoints manifest 已记录被改文件清单(可作数据源) |
| **G73** | 多模态图片输入(用户侧附件) | Claude Code 粘贴图片 | 高(UI 还原/报错截图是最高频视觉输入) | 中-高 | ContentBlock 仅 4 类全文本(ContentBlock.java:51-55);零处 base64/image |
| **G74** | 会话恢复交互式选择器 | Claude Code `--resume` picker | 中(多会话场景下"盲选最近一个"易丢上下文) | 低 | Cli.java:284-297 直接取 `listSessions().get(0)` |
| **G75** | Anthropic thinking 预算 | Claude Code thinking + budget_tokens | 中(补完 `/effort` 的另一半——现在对 Anthropic 明说"暂不生效") | 低-中 | AnthropicProvider.java:227-257 无 thinking 字段;ModelDialect 仅认 OpenAI 方言 |

### 2.3 REPL / TUI 命令面差异(全量对照)

| 命令 | REPL | TUI | 处置 |
|---|---|---|---|
| `/history` `/init` `/usage` `/mode` | ✅ | ❌ | R443 补 TUI |
| `/help` | ❌ | ✅ | R443 补 REPL |
| `/theme` | ❌(仅提示"仅 TUI") | ✅ | R443 双端可用 |
| `/plan` | 仅交互启动路径 | ✅ | R443 改为双端一致(resume 也可切) |

## 3. 循环纪律(沿用 + 本阶段新增)

- 学习→实现→验证(`mvn -o test` 全绿)→工程记录回写;notes 从 378 顺延;commit 带 round 号
- 动手前 `git log` 核实 HEAD(多会话并行是常态,见 notes/363 §0)
- 新命令当轮同步 `/help` 与 README;SRS 状态行**覆盖制**(notes/361 纪律)
- **修缺陷必须留"反向断言"**:每个修复都要有一条测试能在修复前失败(证明缺陷真实存在),
  修复后通过——避免"改了但没测到"和"以为有 bug 其实没有"
- **兼容优先于整洁**:凡涉及磁盘布局的改动(目录前缀、会话路径),一律**双读单写 +
  旧布局可回退**,不做破坏性迁移

## 4. 轮次计划(R441~R450)

### 段一 · 一致性核销(R441~R443)——"先把自己捋直"

| 轮 | 主题 | 要点与验收 |
|---|---|---|
| R441 | 学习+台账:缺陷台账(notes/378) | 固化 G63~G67 五条自身缺陷的证据链与修法方向;定目录语义口径(全局=运行时数据/扩展资产分层;项目层单前缀);决定 `JCC_MODEL` 是"落实"还是"撤宣传" |
| R442 | 修复:配置根与目录前缀(notes/379) | 新增单一路径源(全局/项目 × 数据/资产),`JCC_HOME` 贯通全部根;项目层 settings.json 与 subagents 迁入 `.jclaudecode/`,**旧 `.jcc/` 兼容读**;`/init` 建全套目录骨架;`JCC_MODEL` 落实为"默认模型名"(优先级低于会话 meta 与 `-m`) |
| R443 | 修复:命令面与路径健壮性(notes/380) | REPL/TUI 命令面拉平(§2.3 表);会话目录 cwd-safe 改哈希摘要 + **旧目录兼容读**(`listSessions` 合并两处,不搬数据);断言:中文路径两目录不再碰撞、旧会话仍可 resume |

### 段二 · 可观测与命令面(R444~R447)——"让用户能自己看明白"

| 轮 | 主题 | 要点与验收 |
|---|---|---|
| R444 | 实现:G68 `/doctor`(notes/381) | 六项自检:provider/key 存在性、base URL 与连通(拉一次 models,失败给可读原因)、代理生效值、settings.json 各层解析结果与来源、MCP server 状态、扩展目录清单(skills/commands/agents 计数);输出分组带 ✅/⚠️/❌;不泄露 key(只打前缀+长度) |
| R445 | 实现:G69 占位符 + G70 UserPromptSubmit(notes/382) | 命令模板支持 `$ARGUMENTS`(全量)与 `$1..$9`(分词),无占位符时行为**逐字不变**;`hooks.UserPromptSubmit` 接入 REPL/TUI 两个现成插入点,exit 2 = 拒绝本次输入(文案给原因),stdout 可**替换**输入(裁剪/改写) |
| R446 | 实现:G71 `/compact` 指令(notes/383) | `/compact <指示>` 把指示拼进摘要 prompt;无指示时 prompt 逐字不变;TUI 不再丢弃参数 |
| R447 | 实现:G72 `/diff`(notes/384) | 会话视角:列出本会话被 Edit/Write 改过的文件 + 与检查点基线的行级 diff(零依赖 LCS);`/diff [文件]` 单文件详展;无变更时明确报空;与 `/restore` 在文档中明确分工 |

### 段三 · 多模态与 Provider 深度(R448~R449)

| 轮 | 主题 | 要点与验收 |
|---|---|---|
| R448 | 实现:G73-A 图片块与序列化(notes/385) | `ContentBlock.Image(mediaType, base64)` 进 sealed permits;Anthropic 序列化为 `{type:image,source:{type:base64,...}}`,OpenAI 序列化为 `image_url` data URI;`runOnce` 增加"带附件"变体(旧签名保留,行为不变);**范围声明**:仅用户消息支持图片——OpenAI 的 `role:tool` 消息**不能**携带图片,故工具结果图片明确不做(双 Provider 中立红线) |
| R449 | 实现:G73-B 输入闸 + G75 thinking 预算(notes/386) | `@img:<路径>` 展开为图片附件(类型白名单 png/jpg/jpeg/gif/webp + 单张 5MB + 单消息 4 张闸,超限可读报错);Anthropic 侧 `/effort` 映射 `thinking.budget_tokens`(minimal/low/medium/high → 1024/4096/16384/32768),`JCC_REASONING_EFFORT` 同步生效;`/effort` 对 Anthropic 的"暂不生效"文案改为真实生效 |

### 段四 · 收官(R450)

| 轮 | 主题 | 要点与验收 |
|---|---|---|
| R450 | 版本推进与盘点(notes/387) | `0.5.0` → `0.6.0`(pom=VERSION 同步,sha256 校验链重算);native 镜像按 notes/316 重建并冒烟;release 双路径演练;G63~G75 核销台账;候选池重排(worktree/statusline/output-styles/MCP 通知消费/剪贴板图片) |

## 5. 取舍原则(冲突时)

1. **先修自身,再补能力**:自身不一致(G63~G67)全部排在能力面(G68~G75)之前——
   缺陷会持续误导用户,而缺口只是"暂时没有"
2. **兼容一票否决**:凡改磁盘布局,必须"双读单写 + 旧布局可读";宁可留着旧路径读一个版本周期,不做破坏性迁移
3. **双 Provider 中立是硬线**:任何只在单一 Provider 生效的能力,要么找到两侧等价实现,要么在文档与命令反馈里**明说边界**(G75 的 Anthropic 侧、G73 的工具结果图片都按此处理)
4. 零依赖 + native 兼容一票否决;与既有能力重叠的先核对再动手
5. **盘点无可闭环项时如实记录,不硬造工作**
6. **基线声明**:任何一轮动手前先 `git log` 核实 HEAD——上游多会话并行迭代是常态,
   本计划的轮号/能力面可能已被推进,过期快照不作为动手依据
7. **攒批提交**:按段落里程碑合一次有分量的提交(段一/段二/段三+收官),不逐轮提交
