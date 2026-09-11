# 372 - Todo 任务清单(轮 R435,阶段十 G58)

> 学自 Claude Code 的任务清单工具。动机:长任务里模型"做着做着忘了还有一步"——
> 进度外置成结构化清单,跨轮次可见、可更新,防漏步。

## 1. 落地面

| 组件 | 职责 |
|---|---|
| `tool.TodoStore`(新) | 存储:`<cwd>/.jclaudecode/todos.json`(数组);三态 `pending → in_progress → completed`;id 自增;单条 500 字符截断;容量 50 条;损坏文件按空清单+可自愈 |
| `tool.TodoTool`(新) | 模型侧入口:add/update/list/remove 四动作;update 的 status/text 任传其一 |
| `Cli.run` | 注册(需要 cwd,与 task 同款"就绪后注册"模式;defaultTools 9 不变,注册后含 task/todo 共 11) |
| REPL `/todo` + TUI `/todo` | 人看清单:REPL 多行全量,TUI 单行(≤3 条逐条,更多给计数) |

## 2. 刻意取舍

- **三态不做 blocked 等富状态**:三态够表达"待做/在做/做完",状态越多模型越不会用
- **清单读者首先是模型自己**:工具形态让模型计划时建档、每步勾选;
  /todo 只是人的观察窗,不做人工编辑(要改让模型改,或直接改文件)
- **文件不进 gitignore 自动管理**:清单可能含任务描述,是否入库由用户决定
- **description 说明了工具的用法契约**:"长任务先 add 拆条目,开工置 in_progress,
  完成置 completed"——工具描述即用法教学

## 3. 验收

- TodoToolTest 7 例:持久化 roundtrip(跨实例)/三态流转+render 文案/删除与未知 id/
  超限截断/损坏文件自愈/工具四动作流程/非法输入全分支(缺 text、未知 action、
  非法状态、不存在 id)
