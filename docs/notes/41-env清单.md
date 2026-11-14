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
