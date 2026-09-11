# 354 - dogfooding 三受阻转 REPL goal 进度(轮29)

> 阶段七轮 1。notes/353 候选 1/2。429 第三次复测仍未恢复(insufficient balance,
> 连续三阶段悬置),按预设分支转 REPL goal 进度。

## 1. 实现(REPL /status 补 goal 进度行)

- 落点:Cli 主循环 `/status` 分支——`printStatus` 五行之后,goal 活跃时追加
  `  goal: <describe()>`(含条件/状态/迭代 N/M)
- 数据源与 TUI header 常驻段同源(goalRunner,轮 26 的 progressTag 同一状态机),
  不新增第二份进度口径
- **刻意不动** `statusLines`:它是 REPL/TUI 共同消费方(签名变更须两处同步),
  而 TUI 已有 header 常驻段,再注入会重复;goal 行只在 REPL 侧、且仅活跃时出现

## 2. 验证

- 全量 mvn test:611 绿(2 skipped)——增量一行输出,无行为回归
- 429 期间无法真机跑 /goal 全链路,进度行数据源(active()/statusLine())为既有
  已测路径(GoalRunnerTest 世代覆盖),风险面为零新逻辑

## 3. 教训

"与 TUI 同源"是对抗双端口径漂移的手段,但同源≠同形:TUI 是 header 常驻段(紧凑
progressTag),REPL 是 /status 按需行(完整 describe)——同一状态机、两种呈现密度,
各自贴合界面节奏。
