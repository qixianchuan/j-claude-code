# 445 · R537：GoalRunner 的 /goal stop TOCTOU 竞态（notes/444 挂账收口）

> 2026-10-24 · R536 文档轮在全量测试输出里发现的异步线程 NPE，本轮修复。
> 红绿验证：新写的竞态回归对旧代码确定性失败、对新代码通过。

## 现象

全量测试（判定全绿）的输出里夹着一行异步线程裸死：

```
Exception in thread "jcc-tui-goal" java.lang.NullPointerException:
  Cannot invoke "GoalState.status()" because "this.goal" is null
  at GoalRunner.runLoop(GoalRunner.java:144)
```

测试不断言它，所以门禁照过——但它意味着用户在 TUI 里 `/goal stop` 时，
驱动线程可能无声死掉（连"[goal 已停止]"的口径都可能被打断）。

## 根因：volatile 只保证可见性，不保证"检查后仍有效"

TUI 线程形态（R534 起）：`/goal start/resume` 在 `jcc-tui-goal` 驱动线程同步跑
`runLoop`，`/goal stop` 在**输入线程**直接置 `goal = null`。旧 `runLoop` 里：

- while 条件判了空（`goal != null && ...`）✓
- catch 块里判了空（R534 特意加的"stop 后不说保持 PURSUING"）✓
- **try 块之后第 144 行的 `goal.status()` 没有判空** ✗ —— stop 恰好落在
  `runOnce` 返回与这一行之间时 NPE

类头 Javadoc 声称"共享状态均已具备安全语义"——volatile 解决的是可见性，
解决不了"检查与使用之间字段被置空"的 TOCTOU 窗口；一行代码就能证伪这份声明。

## 修法：循环体入口快照

`runLoop` 循环体开头 `GoalState g = goal;`，体内一律用 `g`：

- `incrementIterations` / 输出轮次 / `goalPrompt(g, iteration)` 全走快照；
- try 后的迭代上限检查加 `goal == g` 守卫——**已 stop 的目标不做任何状态迁移**
  （stop 语义是"立即退出"，不是"又多跑一轮"）；
- while 条件与循环后逻辑继续读 volatile 原字段，stop 后下一轮自然退出；
- catch 里的 `goal == null` 判定保留原样——它探测的正是"live 字段被置空"这个
  事实，用原字段才对。

类头线程口径段补一句：volatile 不保证原子性，循环体内一律用入口快照。

## 回归测试（GoalRunnerStopRaceTest）

确定性复现，不靠循环压测：`GatedProvider`（TestProvider 子类）的主调用先在闩上
报告"已进入"再卡住；主线程此刻执行 `/goal stop`（此刻 goal 必为 null），再放闩让
`runOnce` 正常返回——旧代码下一步必撞 `goal.status()` 的 NPE。

两个测试期接缝的坑（留给后来人）：

1. **AgentLoop 与 GoalRunner 必须共享同一个 ToolRegistry**（生产接线形态）。
   分开传时请求的工具清单恒空，TestProvider 把它当"摘要调用"处理，闩永远不触发。
2. 断言"驱动线程不得抛异常"用 `catch (Throwable)` 记录到数组再 `assertNull`——
   线程池外的裸线程异常不会让 JUnit 用例失败，必须自己接住。

**红绿验证**：`git stash` 掉修复后跑测试，确定性失败，NPE 消息与生产输出
逐字一致；恢复修复后通过。

## 验证

全量 2431 测试全绿（2430 + 本轮 1 例）。
