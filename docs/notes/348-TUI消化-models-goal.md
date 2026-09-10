# 348 - TUI 消化:/models 面板入口 + /goal 接线(轮23)

> 阶段五轮 4。对 notes/345 移交项"TUI 消化 goal 进度呈现、/models 面板化"的闭环。

## 1. 实现(两命令接入 Fullscreen.slashCommand)

| 命令 | 行为 |
|---|---|
| /models | 有参→转 `/model <名>` 复用切换链路(与 REPL 同口径);无参→后台 daemon 线程拉取(渲染循环零阻塞),结果经 `modelsNotice` 纯函数压成单行清单进 notice;失败提示手工切换仍可用 |
| /goal | 惰性创建 GoalRunner(`ensureGoalRunner`,与 REPL 同口径:JCC_GOAL_VALIDATE_CMD 决定验证器,输出走 appendAssistant);busy 中禁止操作;status/pause/stop 内联快路径;开启/resume 因 runLoop 同步长驻→后台 driver 线程驱动并把 busy 置真(运行期输入自动走 steer 插话邮箱) |

- 目标模式输入语义:REPL 拦截普通输入,TUI 有 steer 邮箱故放行为插话,但 notice 明示
  "[目标模式进行中] …输入将作为插话注入下一轮"——两端口径差异显式化而非静默不同
- `Cli.isAnthropicProvider` private→public(TUI /models 与 REPL 共用判定,单一来源)
- helpNotice 断言同步:HelpNoticeTest 命令清单补 /models /goal /rewind

## 2. 验证

- modelsNotice 纯函数用例(单行约束/含 id 与数量/空列表提示),+1 用例:609→610
- 全量 mvn test:610 绿(2 skipped)

## 3. 教训

TUI 命令接线的真正约束是"渲染循环不能等网络、长任务不能占主线程"——/models 用后台线程+
notice 单行通道、/goal 用 driver 线程+busy 复用,都是同一原则的两个实例;
而 goal 活跃时的输入语义差异(拦截 vs 插话)必须显式告知,静默不同义是最差的兼容。
