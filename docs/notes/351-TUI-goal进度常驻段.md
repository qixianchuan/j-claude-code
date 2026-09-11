# 351 - TUI goal 进度常驻段(轮26)

> 阶段六轮 2。notes/349 候选 2:goal 进度从 appendAssistant 消息流升级为状态栏常驻进度段。

## 1. 实现(四处接缝)

| 组件 | 改动 |
|---|---|
| GoalRunner | +`progressTag()`:紧凑进度串 `goal:PURSUING 3/10`(status+iterations/maxIterations),无目标返回空串(状态栏不占位) |
| UiState | +`goalStatus` 字段(常驻段,非一次性 notice) |
| Layout | 首行 header 追加 `\| [goal:...]` 段(空时不加),与 model/session/busy 同行 |
| Fullscreen | 三处同步:appendGoalLine(每条 goal 输出刷新)、/goal 快路径(status/pause/stop 内联后即时反映)、driver 收尾(终态 progressTag 为空 → 状态栏清位) |

## 2. 过程教训(测试失败揭示的真实结构)

初版把进度段加在**消息区后的固定槽位行**(token/msg 计数所在行),测试立即失败——
Layout 其实有两条状态行:首行 header(`jcc | model | session | busy`)与槽位行(计数)。
进度信息用户要**始终可见**,放 header 才对;槽位行的计数是辅助信息。断言写在测试里
恰好充当了"信息层级"的裁决:一遍跑出信息架构错误,比 code review 更快。

## 3. 验证

- LayoutTest +`statusBarShowsGoalProgressWhenPresent`(无目标不含 goal 段/有目标首行含 [goal:PURSUING 3/10]),+1 用例:610→611
- 全量 mvn test:611 绿(2 skipped)

## 4. 教训

状态栏增强先问"哪一行":header=身份与实时态(始终可见),槽位行=统计与计数。
放错行的功能测试会立刻失败——这不是测试太严,是布局的信息层级本来就该被测试锁住。
