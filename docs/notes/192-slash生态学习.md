# 192 · 学习:官方 slash 命令生态与 /status 设计(round 250)

> 学习轮(2026-09-09)
> 来源:官方 slash-commands 文档(code.claude.com/docs/en/slash-commands、/commands)+ 源码审计(Cli 现有命令)。

---

## 1. 官方生态事实(2026 文档)

| 命令 | 官方语义 | 立即执行? |
|---|---|---|
| `/status` | version、model、account、connectivity、session type、MCP 连接、权限模式 | 是,响应中也不打断 |
| `/cost` | /usage 别名:session 成本、token 用量(API 用户) | 是 |
| `/doctor` | 安装/配置体检(duplicate 安装、PATH、settings 解析失败) | 是 |
| `/context` | 上下文占用可视化(彩色网格) | 是 |
| `/usage` | 订阅限额与速率状态 | 是 |

关键设计:状态类命令"run immediately without interrupting the response"——在模型响应中键入也立即执行。

## 2. jcc 现状审计(源码)

| 现有命令 | 缺口 |
|---|---|
| /exit /compact /model /plan /theme /init /help | 无任何"状态一览"命令——用户要知道模型/token/会话位置需看 TUI header(区块模式无) |

## 3. R251 迭代方向(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 只做 `/status` | 对齐官方"状态一览"最小集:provider/model、会话文件路径与消息数、上下文占用(TokenEstimator statusText 已有)、plan 模式、JCC_THEME;不做 account/connectivity(无对应概念) |
| D2 | 数据源 | REPL 主循环现成的 provider.info()、session、loop 状态;区块与 TUI 两模式共用实现(REPL 层函数,输出到 out) |
| D3 | 不做 /cost | 无计费数据(API key 计费由用户侧管);记开放项 |
| D4 | 不打断语义 | jcc 为同步 REPL,响应中无法键入,天然满足;文档注明差异即可 |
