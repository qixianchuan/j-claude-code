# 328 - Goal/Loop 持续执行(soloncode-ref 精读)

> 轮 H 学习输入。参照:`soloncode-ref/soloncode-cli/.../command/builtin/` 的
> GoalState / GoalValidator / GoalTalent / GoalCommand / LoopScheduler。

## 1. 参照设计的本质

1. **Goal = 有状态机的持续任务**:6 态 PURSUING ⇄ PAUSED → ACHIEVED|BUDGET_LIMITED|
   ITERATION_LIMITED,BLOCKED(模型主动声明)→resume。终态三选:达成/预算尽/轮数尽
2. **完成必须过验证器**:模型 goal_update(complete) 只触发验证,不直接定终态;
   validator(TestsPass 等)失败 → rejectAchievement 退回 PURSUING 继续干——
   "自证完成"不可信,证据才是
3. **动态工具暴露**:isSupported 仅在存在活跃 goal 时暴露 goal_get/goal_update,
   无 goal 时工具列表零噪音
4. **预算三闸**:token 预算(消耗/上限,warning 70%/critical 85%)、迭代上限、时长上限;
   任一触顶即终态,防止无限循环烧钱
5. **循环驱动在调度器**:LoopScheduler 反复"组装提示→跑一轮→检查状态机",
   每轮开始把 goal 状态注入上下文(模型感知还剩多少预算/轮数)

## 2. 落地到本项目(简化取材)

| 参照 | 本项目 |
|---|---|
| 6 态状态机 | 同款 6 态(不可变值语义,纯 Java 无框架) |
| GoalValidator 接口 | `GoalValidator` + 内置 `TestsPassValidator`:跑 Bash(mvn test/失败返回非零即 fail),detail 带退出码与输出尾部 |
| goal_get/goal_update 工具 | `GoalTool`(单工具 action=get/update;update=complete 必须过 validator,blocked 直接暂停) |
| isSupported 动态暴露 | 简化:goal 激活时注册进 tools,终态后移除(ToolRegistry 同名覆盖/移除已有) |
| LoopScheduler | `GoalRunner`(cli 包):while 活跃态→runOnce→检查预算/迭代→终态;无 goal 时不转 |
| /goal 命令 | REPL `/goal <条件>` 开启;`/goal status` 查看;`/goal pause|resume|stop` 控制 |

## 3. 设计要点

- 状态机变量 volatile 单实例;预算消费按"每轮 turn 估算"累进(TokenEstimator)
- validator 在**主循环线程**跑(目标模式本就是长驻前台任务,与 steer 共存:
  插话邮箱在 goal 轮间照常注入)
- /goal 与普通对话互斥:goal 活跃时 REPL 输入仅限 /goal 控制子命令(防误发对话打断迭代)

## 4. 验收口径

- `/goal <条件>` 后连续迭代;模型声明 complete 时 TestsPass 失败 → 退回继续(测试:假 validator)
- 预算/迭代触顶 → 终态 BUDGET_LIMITED/ITERATION_LIMITED,循环停止
- goal 激活→终态后工具移除;blocked→resume 恢复 PURSUING
