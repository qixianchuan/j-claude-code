# 37 · /help 文档刷新学习(round 36 计划)

> 学习记录(2026-09-07)
> 目的:审计当前 help 输出,找出缺失项,更新帮助文本以反映 v0.3~v0.4+ 所有新增功能。
> 输入:Cli.java L733~749 help 方法审计。

---

## 1. 当前 help 输出审计(Cli.java L733~749)

| 现有内容 | 状态 |
|---|---|
| 用法:jcc / -p / --dangerously-skip-permissions / --resume / --model | ✅ 有 |
| 交互内斜杠命令:/exit / /compact / /model | **缺 /plan、/init** |
| 界面:TUI/区块降级 | ✅ 有 |
| 环境变量:ANTHROPIC_API_KEY / JCC_PROVIDER | **缺 JCC_TUI、JCC_MCP_GET_STREAM、JCC_BASH_DEFAULT/MAX_TIMEOUT_MS** |

## 2. 缺失项清单

| 缺失 | 说明 |
|---|---|
| **/plan 斜杠命令** | round 25 实现,help 未提及 |
| **/init 斜杠命令** | round 35 实现,help 未提及 |
| **--plan 旗标** | round 25 实现(启动即 plan),help 未提及 |
| **--system-prompt <file>** | round 26 实现(自定义系统提示词),help 未提及 |
| **JCC_TUI 环境变量** | 已提及在界面段,但格式不一致(应与其他 env 同列) |
| **JCC_MCP_GET_STREAM** | round 34 实现(GET 下行流开关),help 未提及 |
| **JCC_BASH_DEFAULT/MAX_TIMEOUT_MS** | round 27 实现(Bash 超时可配),help 未提及 |
| **JCC_ANSI** | 未提及(区块/全屏降级控制) |
| **MCP 配置说明** | .mcp.json 格式未提及 |
