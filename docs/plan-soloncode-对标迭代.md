# 对标迭代规划 —— 学习 SolonCode,丰富 jClaudeCode

> 制定时间:2026-09-10
> 输入:对 `soloncode-ref`(SolonCode v2026.9.8)与本项目(当前 v0.4,452 测试全绿)的结构调研
> 方法:沿用本项目"学习→规划→实现→验证"的轮次循环,每轮学习输入回指 soloncode-ref 源码位置

---

## 1. 两项目定位对比

| 维度 | SolonCode (soloncode-ref) | jClaudeCode (本项目) |
|---|---|---|
| 形态 | CLI + Web + Desktop(Tauri)+ IM 通道 | 纯终端(交互 REPL + 全屏 TUI) |
| 运行时 | Solon AI 框架,Java 8~26 | 零依赖自研,Java 21,GraalVM native |
| 生态 | Skills/Agents/Commands/扩展插件 + Market 市场 | 无扩展体系(仅斜杠命令 + MCP) |
| 子代理 | 有(taskId/reasonId 分组,并行多任务) | 无 |
| 自动化 | Goal 持续执行 + Loop 定时循环(带验证器) | 无 |
| 程序化接入 | soloncode-sdk-java(Transport/Hooks/权限回调) | 仅 headless -p |
| 会话能力 | rewind/回退重做/检查点/janitor 清理 | JSONL 落盘 + resume + 压缩 |
| 交付渠道 | 微信/钉钉/飞书 IM、Web 流式(SAEP 2.0 协议) | 无 |
| 模型管理 | 供应商/模型发现适配器(OpenAI/Anthropic/Google/Ollama)、方言适配、缓存率优化 | 双 Provider 手工配置 |
| 工程方法 | 迭代快、功能面广 | 文档先行(SRS/ADR/notes 320 份)、测试密集 |

**结论**:本项目在"单轮 Agent 质量"(压缩、权限、MCP、原生编译、测试)上更扎实;SolonCode 在"生态与多端交付"上领先。迭代的取材方向就是后者中**不破坏本项目零依赖、可原生编译两条约束**的部分。

---

## 2. 差距清单(按价值/可行性排序)

| # | 能力 | soloncode-ref 参照 | 价值 | 与本项目约束的相容性 |
|---|---|---|---|---|
| G1 | 子代理系统(task 工具、并行、事件分组) | `portal/web/event` 的 taskId/reasonId 模型、`UPDATE_LOG` 子代理系列修复 | 高(复杂任务拆解是 Agent 能力天花板) | 高——纯 Java 可自研,无新依赖 |
| G2 | 运行中"插话"(steer) | `SteerInterceptor` + `SystemUserInputPayload` | 高(长任务中途纠偏,体验质变) | 高——AgentLoop 加输入旁路即可 |
| G3 | 会话 rewind/检查点 | `SessionRewindService`、Desktop checkpointService | 中高(危险操作可回退) | 高——JSONL 追加模型天然支持 |
| G4 | Skills/自定义命令/全局目录约定 | `release/skills/`、`release/commands/memory.md`、`~/.soloncode/` 布局 | 高(生态入口;且 /init 已有基础) | 高——就是文件约定 + 提示词注入 |
| G5 | 长期记忆(MemoryProvider) | `memory/MemoryProvider`、`memoryService` | 中高 | 高——纯文件实现 |
| G6 | Goal/Loop 持续执行模式 | `command/builtin/Goal*`、`Loop*`(调度器+验证器) | 中(自动化场景,依赖子代理先落地) | 中——需后台调度,注意 native 兼容 |
| G7 | LSP 诊断接入 edit/write | `ToolLspDiagnostic`、ToolPresentationFilterLspTest | 中(编译错误即时反馈) | 中——LSP 客户端自研量不小 |
| G8 | 模型发现/方言适配 | `config/models/` 四家 adapter、ModelSpecService | 中 | 中——HTTP 拉取模型列表即可起步 |
| G9 | SDK/无头 HTTP 服务化 | `soloncode-sdk-java` Transport 抽象、`run-headless-mode-http.md` | 中(为 Web/桌面/IM 铺路) | 中——HTTP server 需选型(jdk.httpserver 可零依赖) |
| G10 | 多端交付(Web/Desktop/IM) | `portal/web`、`soloncode-desktop`、`channel/*` | 高但工程量巨大 | 低——违背"终端优先"现阶段定位,远期 |

---

## 3. 迭代路线(按轮次循环推进,每轮:学习→规划→实现→验证)

### 第一阶段 · 交互能力升级(G2 → G3 → G1)

- **轮 A|G2 插话(steer)**:学习 SteerInterceptor + SystemUserInputPayload 的注入时机;在 AgentLoop 增加用户输入旁路——下一轮组装请求前合并插入文本。验收:长任务运行中输入补充指令,模型在下一轮可见。
- **轮 B|G3 会话 rewind**:学习 SessionRewindService;按 JSONL 行号/消息序号回退并落盘 rewind 标记。验收:`/rewind` 可回退到指定工具调用前,resume 后状态一致。
- **轮 C|G1 子代理(上)**:学习 task 分组模型(taskId/reasonId);设计本项目的 SubAgent 运行时(独立上下文 + 汇总回主循环),先做串行。验收:主代理能派发"探索类"子任务并拿到摘要结果。
- **轮 D|G1 子代理(下)**:虚拟线程并行多子任务(工具层已有并行先例),结果分组呈现到 TUI。验收:两个只读子任务并行执行,总耗时应低于串行。

### 第二阶段 · 生态入口(G4 → G5 → G8)

- **轮 E|G4 Skills 与自定义命令**:学习 release/skills 结构 + commands/*.md;约定 `~/.jclaudecode/{skills,commands}/`,提示词分层注入(SystemPrompts 已有分层)。验收:自定义 skill 出现在 /help 与模型提示词中。
- **轮 F|G5 长期记忆**:学习 MemoryProvider 语义;项目级 MEMORY.md + 全局记忆,读写工具化。验收:跨会话记住用户偏好并在后续会话生效。
- **轮 G|G8 模型发现**:学习 config/models adapter;`/models` 从 OpenAI 兼容端点拉取模型列表并切换。验收:配置 base_url+key 后可列出并切换模型。

### 第三阶段 · 自动化与服务化(G6 → G9,视前两阶段收益决定)

- **轮 H|G6 Goal/Loop**:学习 LoopScheduler + Validator(TestsPass/BuildPass);"目标模式=持续迭代直至验证器通过"。
- **轮 I|G9 无头 HTTP**:学习 run-headless-mode-http.md;用 JDK 内置 httpserver 暴露 SSE 流(为将来 Web 前端铺路,仍零依赖)。

### 暂不纳入

- G7 LSP(自研客户端成本高,收益集中在 IDE 形态)、G10 多端交付(与终端优先定位冲突,待 G9 完成后再评估)。

---

## 4. 推进纪律(沿用现有规矩)

1. 每轮学习笔记落到 `docs/notes/`,编号顺延,标注"落地到哪"
2. 动手前先核实现状(本项目多次发生过"规划的特性其实已实现")
3. 每轮结束:测试全绿 + 文档三处必查(SRS 头 / 工程记录节奏表 / README 状态行)
4. 任何新能力不得引入第三方运行时依赖、不得破坏 native 编译(每阶段末跑一次 `mvn -Pnative` 冒烟)

---

## 4. 第二轮对标(2026-09-14,R494/R495)

> 输入:soloncode-ref **v2026.9.12**(第一轮对标时是 v2026.9.8)。第一轮的 G1~G10 大部分已落地
> (子代理/插话/检查点·rewind/Skills·命令/记忆/模型发现),本轮改问:"**它最近在做什么、有哪些判断值得抄**"。

**结论:优势仍在生态与多端,但那部分依赖 Solon AI 框架与 Reactor,对零依赖约束不适用**(逐条排除见 notes/404 §4)。
真正可抄的是两类**工程判断**:

| 抄了什么 | 为什么值 |
|---|---|
| `SessionJanitor` 的三条清理纪律 | 它把"清理"这件事的**判据**想清楚了:只删可证明是垃圾的、留新鲜度保护窗口、失败不致命。我们的数据根已积 12861 个目录/7228 个空壳,而"先建目录后写转写"让活会话与垃圾同形 —— 这个判据正好对症 |
| agents frontmatter 的 `disallowedTools` / `hidden` | 白名单与黑名单**正交**,冲突时收敛到更窄的一侧;`hidden` 解决"角色多了清单本身占上下文"。两个字段都是小改动、大杠杆 |

**未吸收(带触发条件,见 notes/404 §5)**:`enabled`(已有等价机制)、agents 的 `model`(牵动 provider 装配链)、
steer 的 `runId` 隔离(我们的 steer 无运行期并发投递窗口)、转写的 `schemaVersion`(现在没有第二个读者)、
以及**反向判断:它在减工具省上下文,我们在加 —— 每次新增工具前先问"调用频率撑得起它常驻的上下文成本吗"**。
