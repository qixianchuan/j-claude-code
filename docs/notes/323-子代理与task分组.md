# 323 - 子代理与 task 分组(soloncode-ref 精读)

> 轮 C 学习输入。参照:`soloncode-ref/docs/saep-2.0-refactor-blueprint.md` §2/§3.4、
> `WebController` hints(子代理定义= name/description)、`GeneralGroupDo.subagentEnabled`。

## 1. 参照模型的本质

1. **子代理= 独立 ReAct 运行**:有自己的 agentName(general/explore/plan…),事件经信封
   taskId 归组;task 组由首条携带 taskId 的事件**隐式开启**,结束时发 task.done
2. **三级标识**:taskId(哪个子任务组)/ reasonId(哪一轮)/ agentName(谁产出的);
   子任务事件填父 runId——归属关系靠信封而非嵌套结构
3. **互斥收口**:只有子代理发 task.done;主代理整轮结束发 system.trace,
   避免"子代理完成后又输出 trace"的重复结算
4. **定义即数据**:子代理只是 name+description 的定义( 来自 ~/.soloncode/agents/),
   模型用 @name 提及;工具面板标题用 `agentName/toolName` 区分归属
5. **并行多任务**:task.done.isMultitask 标识并行批次

## 2. 落地到本项目(轮3 串行,轮4 并行)

| SAEP 概念 | 本项目对应 |
|---|---|
| 子代理 ReAct 运行 | `TaskTool`:以子任务 prompt 起一个独立 `AgentLoop`(独立 Session/只读工具集) |
| agentName | 工具名固定 `task`,入参带 `subagent` 名(默认 `explore`) |
| task.done → 主循环 | 子循环 `TurnResult.finalText` 作为 ToolResult 回填主会话 |
| taskId 事件分组 | 轮3 简化:observer 前缀 `[task:<name>] ` 区分归属;轮4 并行时升级分组呈现 |
| 只读约束 | 子循环工具集= Read/Glob/Grep/RepoMap(探索类),写/执行类不进子循环 |

## 3. 设计要点

- `TaskTool.invoke` 内:新建临时会话文件(子代理过程可追溯、崩溃不损主会话)→
  独立 PermissionGate(同规则)+ alwaysAllow approver?否——子循环沿用主 gate/approver,
  只读工具本就自动放行;子循环 maxTurns 独立(默认 15,防失控)
- 主循环的 `FileStateCache` **不共享**(read-before-write 状态各管各的;子循环只读无写)
- runner 接缝:`TaskTool(SubAgentRunner)` 函数式注入,provider/loop 构造留在交互层,
  测试可注入假 provider;`/model` 切换时重建 tools(与 newLoop 同生命周期)

## 4. 验收口径

- 主代理发 task 工具调用 → 子循环完整跑完(多轮工具)→ 摘要回填主会话 tool_result
- 子循环工具越权(尝试写类工具)不可能:工具集静态只读
- 子会话文件独立落盘,主会话无子过程噪音
