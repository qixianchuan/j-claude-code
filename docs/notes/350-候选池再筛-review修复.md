# 350 - 候选池再筛:阶段五新代码 review 修复(轮25)

> 阶段六轮 1。notes/349 候选 4。dogfooding 补验经探测仍被 429 阻塞(2026-09-11 复测),
> 按预设分支转候选池再筛:对阶段五代码提交(1141372 OAuth state / 46c076d TUI /models+/goal)做 review 扫描。

## 1. 扫描发现(3 处,全为轮 23 TUI /goal 接线的缺陷)

| 缺陷 | 根因 | 修复 |
|---|---|---|
| /goal 首调必 NPE | `ensureGoalRunner` 捕获 `loop` 字段,而 loop 仅在 startWorker//model 时赋值,首个任务前为 null | null 时现建 goal 专用 loop(`newLoop(provider)`) |
| goal 输出全部不可见 | GoalRunner 的 out 复用 `appendAssistant`,但 currentAssistant 仅在 startWorker 设置;goal 从不创建 block → appendAssistant 在 null 时静默丢弃 | 新增 `appendGoalLine`:独立落 "goal" 绿色块(同步 state 锁),不依赖 worker 生命周期 |
| /model 切换后 goal 持旧 loop | goalRunner 惰性创建后不再跟随模型切换 | 新增 `onModelSwitched()` 同步点:/model 成功分支置空 goalRunner,下次 /goal 重新 ensure |

OAuth state 提交(1141372)扫描无缺陷:state 校验拒短路不交付 code、volatile 登记、
extractParam 共享解析口径均正确。

## 2. 验证

- 全量 mvn test:610 绿(2 skipped)——修复为纯增量(新增方法/一行调用),无行为回归
- 缺陷链完整性:三处同根(loop 字段生命周期与 goalRunner 生命周期的错位),一并修

## 3. 教训

"输出通道静默丢弃"是最阴的缺陷类型:appendAssistant 的 null-guard 本意是防 NPE,
却让 goal 输出无声消失——不跑真机根本看不见。review 扫描时对"防御性 null 检查"
要多问一句:吞掉之后,调用方的输出去了哪里?
