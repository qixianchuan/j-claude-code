# jClaudeCode

用 Java 实现的**终端 AI 编程助手**(Java 版 Claude Code):在本地代码仓库里,通过多轮
"思考 → 调用工具 → 看结果"的自主循环,帮你读代码、精确改文件、跑命令与测试。

> **项目状态:v0.1 骨架(编译通过,可本地运行)。**
> 这是一个**文档先行、学习驱动**的项目:需求见 SRS,设计决策见 ADR,输入来源见学习笔记,
> 全部按"先学透再动手"的节奏推进 —— 详见 [docs/PLAN.md](docs/PLAN.md)。

## 特性(v0.1)

- **Agent loop**:流式对话循环,模型自主调用工具直到任务完成;支持 `max_turns` 防失控、Ctrl+C 中断
- **工具集(6 个)**:`Bash`(执行命令)· `Read`(读文件/列目录)· `Edit`(精确替换,带
  read-before-write 与 mtime 校验)· `Write`(新建/覆盖)· `Glob`(按模式找文件)· `Grep`(按正则搜内容)
- **权限门**:只读操作自动放行,写文件/命令默认逐条确认;支持 `--dangerously-skip-permissions`
- **会话持久化**:每条消息先落盘 JSONL(`~/.jcc/projects/<项目>/<会话>.jsonl`),崩溃可恢复
- **多 Provider 抽象**:`ChatProvider` 接口 —— 已实现 Anthropic 与 OpenAI 兼容适配器
  (可接 OpenAI / DeepSeek / 本地 Ollama 等,`JCC_PROVIDER=openai`)
- **headless 预留**:`-p` 单次执行,输出 JSON,可供 CI 调用(写操作默认拒绝)

## 快速开始

要求:JDK 21+、Maven 3.9+。

```bash
# 构建(产出 target/jcc.jar)
mvn -q -DskipTests package

# 设置 API Key(仅从环境变量读取,绝不入库/入日志)
export ANTHROPIC_API_KEY=sk-ant-...

# 交互模式
java -jar target/jcc.jar

# 或 headless 单次执行(输出 JSON)
java -jar target/jcc.jar -p "帮我看看这个仓库结构并总结"

# 需要它自主改文件/跑写命令时,可跳过确认(危险,慎用)
java -jar target/jcc.jar --dangerously-skip-permissions
```

其他环境变量:

| 变量 | 说明 |
|---|---|
| `ANTHROPIC_MODEL` | Anthropic 模型名,默认 `claude-sonnet-4-6` |
| `JCC_PROVIDER` | `anthropic`(默认)或 `openai`(OpenAI 兼容,需 `OPENAI_API_KEY` + `OPENAI_BASE_URL` + `OPENAI_MODEL`) |

## 文档导航(先读这些再动手)

| 文档 | 内容 |
|---|---|
| [docs/srs.md](docs/srs.md) | **软件需求规格说明书**(v0.2):FR/NFR、验收标准 —— 一切开发的唯一依据 |
| [docs/design/](docs/design/) | **ADR-001~004**:数据模型/会话、Provider 抽象、工具框架与权限门、压缩策略 |
| [docs/notes/](docs/notes/) | **学习笔记 01~05**:agent loop 概念、压缩与工具契约、opencode 对照、权限官方口径、源码深度解析 |
| [docs/LEARNING.md](docs/LEARNING.md) | 学习清单与顺序(输入来源地图) |
| [docs/PLAN.md](docs/PLAN.md) | 从学习到构建的路线图 |

## 代码结构

```
src/main/java/dev/jclaudecode/
├── Main.java          # 入口
├── cli/               # 交互 CLI + headless(-p)
├── loop/              # Agent loop、系统提示词、权限确认(Approver)
├── llm/               # ChatProvider 抽象 + Anthropic 适配器(SSE 解析)
├── model/             # Provider 中立的消息/内容块模型
├── session/           # 会话 + JSONL 持久化
└── tool/              # 工具框架、权限门、6 个内置工具
```

## 路线图

- **v0.1(基本完成)**:双 Provider(Anthropic/OpenAI 兼容)+ 6 工具 + 权限门 + 会话 JSONL + CLI;
  剩:真实网络联调(验收 A1/A6,需用户 API key)与 `--resume`
- **v0.2**:会话 `--resume`、上下文压缩(策略已定,见 ADR-004)、token 估算提示
- **v0.3+**:权限规则文件(命令级白名单)、plan mode、MCP、区块式 TUI、GraalVM 打包

## 许可

遵循原仓库模板许可;详见各文件头部与仓库设置。
