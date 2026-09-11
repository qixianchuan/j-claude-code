# 370 - 生命周期 hooks 落地(轮 R432,阶段十 G54)

> 学自 Claude Code hooks / Codex hooks;事件集裁剪与安全口径见 notes/369 §2。

## 1. 落地面

| 组件 | 职责 |
|---|---|
| `tool.Hooks`(新) | 规则匹配(正则全串匹配,空 matcher=全部)+ 事件载荷装配 + 进程执行(ShellRunner 平台 shell/stdin JSON/超时强杀)+ 裁决语义(exit 2 阻断/0 放行/其它警告放行) |
| `SettingsManager` | +`HookRule`/`HooksSettings`/`loadHooks`:两层合并(先全局后项目,列表累加——hooks 是动作,重复配置=有意执行两次);缺 command 的规则跳过;坏层跳过不崩 |
| `AgentLoop.invokeTool` | **PreToolUse 在权限裁决之后**(只能加限制不能放行——被注入的 hook 不可能变成权限门后门);阻断转 is_error tool_result,文案带"settings.json"指路;**PostToolUse 经 finally 统一触发**(覆盖成功/三类异常全部出口),失败只告警不反悔结果 |
| `AgentLoop.runOnce` | **Stop 经 finishTurn 统一触发**(正常结束/max_turns/预算熔断三个出口);异常路径不触发(异常已是需要人看的信号) |

## 2. 关键实现决策

- **stdin JSON 最小集**:`{event, tool, input, cwd, timestamp}`;PostToolUse 带成功/预览,
  Stop 带停因——脚本判断所需的最少信息,不多发
- **超时强制存在**:`JCC_HOOK_TIMEOUT_MS`(默认 10s,`<=0` 回退默认)——无超时的 hook
  会永久挂死 agent,不给这个选项;超时强杀后按非零处理(警告放行,PreToolUse 不阻断)
- **stdout/stderr 并发排空再 waitFor**:缓冲区写满卡死子进程是 ProcessBuilder 经典死锁
  (与 BashTool 双流排空同一坑);虚拟线程排空,随等待生命周期
- **stderr 才是阻断理由,stdout 留给正常输出**:与 Claude Code 同口径
- **进程接缝 `ProcessStarter`**:函数式接口注入(与 ToolContext.PermissionAsker 同模式),
  单测不真跑 shell;真实进程链路由 AgentLoopHooksTest 端到端覆盖(真写 settings.json +
  真跑 `exit 2`,PowerShell/sh 同语义跨平台)
- **阻断发生在读取之前**:端到端断言转写文件里绝无文件内容——阻断必须真的拦在前面

## 3. 刻意取舍

- **UserPromptSubmit 不做**(notes/369 §2):唯一在 UI 层的事件,REPL/TUI 双入口会造
  第二口径;候选池等真实诉求
- **不做 prompt/agent 型 hook**:会调模型,费用复杂度跳档
- **不做 async hook**:异步结果要"下一轮注入",牵动会话协议
- **非零退出不重试**:hook 失败是配置问题,重试只会重复失败

## 4. 验收

- HooksTest 8 例:阻断+理由来自 stderr/matcher 不匹配不执行/空 matcher 全匹配/
  exit 1 警告放行/非法正则按不匹配/stdin 载荷逐字段/PostToolUse+Stop 触发且失败不抛/
  超时解析回退
- SettingsManagerTest +3:两层合并不去重/坏层跳过+缺 command 过滤/无文件空配置
- AgentLoopHooksTest 1 例(端到端):真实 settings.json + 真实进程 → 阻断转 is_error、
  循环跑到收尾、**转写中绝无被拦文件的内容**
- 639 → 651 绿(+12,无用例删减)
