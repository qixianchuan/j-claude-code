# 293 · 学习:jline-reader 引入评估——决策:不引入(R356,round 356)

> 学习轮(2026-09-09)
> 依据:计划 R356 行;notes/281 §4 遗留决策项(↑↓ 交互调取的前置)。

---

## 1. 评估数据

| 维度 | 现状 |
|---|---|
| 依赖 | pom 仅 `jline-terminal`;`jline-reader` 不在本地仓库,需新增依赖+联网拉取(阿里云镜像可达,但违背"零新增依赖"原则) |
| 生产改造面 | Cli.java 7 处 BufferedReader;runRepl 的 reader 贯穿审批/主循环/plan 审批三分发 |
| 测试改造面 | CliReplTest **10 处** BufferedReader(StringReader)注入——ConsoleReader 需 Terminal 实例,StringReader 无法直接适配,需引入"输入源抽象层"才能保测试 |
| 降级路径 | 非 tty(管道/headless)下 ConsoleReader 行为需专门处理(dumb terminal 检测+原生 readLine 回退),Windows 下还有 raw mode 与系统终端竞争问题 |
| 价值 | ↑↓ 调取上一条命令——舒适度增强;**G50 已交付持久化 + /history 回看**(notes/281),核心痛点已解 |

## 2. 决策:不引入(维持现状)

- 价值/成本比不足:一个舒适度增强 vs 新依赖 + 输入源抽象层 + 17 处注入面改造 + 双降级路径风险;
- ↑↓ 调取候选**顺延**至未来(若 REPL 大改或用户提出强需求再评估),不在本计划段硬做;
- 与 R344 的 plan §4 修正一脉相承:当时因 jline-reader 缺失改走"持久化+/history"形态,本轮正式把"不引入"定为记录在案的决策(非悬而未决)。

## 3. R357 动作

- R357 按计划降级为记录性收口(决策已在本笔记,零代码改动)。

## 4. 验证

- mvn test 441/0 全绿(纯评估轮)。
