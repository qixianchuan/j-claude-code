# LEARNING —— 学习清单与顺序

> 原则:先有输入,才有输出。不急着写代码,先把别人怎么把这件事做成研究透。
> 更新:2026-09-06

## 学习目标

做一个"Java 版 Claude Code":终端里的 AI 编程助手,能读项目、改代码、跑命令。
为了这个目标,分四类输入去学,每类解决一个不同的问题。

## 四类输入清单

### 第一类:官方的"标准答案" —— 建立系统地图

| 资料 | 语言/类型 | 学什么 | 状态 |
|---|---|---|---|
| [code.claude.com/docs](https://code.claude.com/docs/en/overview) + `anthropics/claude-agent-sdk` | Python/TS | agent loop 权威定义、内置工具、权限、hooks;"Client SDK 手动实现 tool loop"那段就是我们要用 Java 复刻的参照 | 学习中 |
| `Kuberwastaken/claurst` 的 `spec/` 目录 | Rust clean-room | 现成的 "Claude Code 行为规格":架构、数据流、工具契约(合法,读它比读源码快) | 学习中(已 clone) |

### 第二类:完整开源实现 —— 学"怎么把 agent 做成产品"

| 仓库 | 语言 | 学什么(具体到模块) | 状态 |
|---|---|---|---|
| `sst/opencode` | TS | client/server 架构、事件溯源、compaction(上下文压缩)、permission/authorize hooks、LSP | 待学 |
| `paul-gauthier/aider` | Python | repo map(给模型喂哪些代码)、三种 edit 格式(search/replace、diff、整文件) | 待学 |
| `block/goose` / `charmbracelet/crush` | Rust / Go | TUI 与 agent runtime 怎么接线、权限确认 UX | 待学 |
| 参考:openai/codex、qwen-code、claurst 本体 | 多语言 | 不同产品的取舍对比 | 待学 |

### 第三类:Java 生态 —— 把思路翻译成 Java 时的现成轮子

| 仓库 | 学什么 | 状态 |
|---|---|---|
| `langchain4j`(重点 `langchain4j-anthropic` 模块) | @Tool → JSON Schema、流式 + tool_use 的 Java 实现、MCP | 待学 |
| `modelcontextprotocol/java-sdk` | 官方 MCP Java SDK | 待学 |
| `jline/jline3`、`Lanterna` | 终端输入 / 终端 GUI | 待学 |
| GraalVM native-image | 单文件二进制打包 | 待学 |

### 第四类:灰区(参考可以,别当设计依据)

| 仓库 | 说明 |
|---|---|
| `frozenshin/claude-code-source-code` | 从 npm source map 还原的 Claude Code TS 源码;仅供个人技术研究,禁止商用 |

## 建议顺序(每步先读后想,最后动手验证)

1. **概念地基**(进行中):官方 docs 的 agent loop + claurst spec → 脑子里有"系统地图"
2. **精读一个实现**:opencode 的 compaction / tool registry,或 aider 的 edit 格式
3. **扫 Java 侧轮子**:langchain4j-anthropic 流式工具调用 + MCP SDK + JLine3
4. **输出倒逼输入**:写几十行最小 loop(Anthropic 流式 + 一个工具)验证理解,不算正式开工
