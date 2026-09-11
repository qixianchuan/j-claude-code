# 369 - Claude Code hooks 语义(轮 R431,阶段十 G54 学习)

> 参照:Claude Code hooks 官方文档(2026-09 现状,notes/363 调研时核对)与 Codex 的
> codex.json hooks。两者都把 hooks 当**确定性自动化层**——模型不可靠的事
> ("每次编辑后都跑 lint")交给生命周期钩子保证。

## 1. 参照设计的本质

1. **hooks 与 skills 的本质区别**:skills 是"模型按需加载的知识"(软约束,模型可能忘),
   hooks 是"事件必然触发的动作"(硬约束,配置了就一定跑)。官方博客的判据:
   "想要**每次都发生**、不许商量的 → 写 hook"。
2. **事件 = agent 生命周期的检查点**:SessionStart/UserPromptSubmit/PreToolUse/
   PostToolUse/Stop…其中 **PreToolUse 可阻断**是安全与规范的关键——
   "不许动 .env"、"编辑后必须过 lint 不过就退回"都靠它。
3. **命令型 hook 的契约**:事件上下文以 **JSON 从 stdin 注入**,hook 进程的
   **退出码表达裁决**(Claude Code:exit 2 = 阻断,stderr 反馈给模型;exit 0 = 放行);
   阻断理由进 stderr 而非 stdout——stdout 留给正常输出。
4. **崩溃与超时不能带崩主循环**:hook 是用户配置的外部进程,挂了/死了只能降级
   (警告+放行),绝不能把 agent 循环炸掉——与 invokeTool 的 RuntimeException 兜底
   (notes/340)同一纪律。

## 2. 本仓的最小事件集(v1)与刻意裁剪

| 事件 | 采纳 | 理由 |
|---|---|---|
| PreToolUse(可阻断) | ✅ | 核心价值:规范兜底 + 安全兜底 |
| PostToolUse | ✅ | auto-lint/auto-test 的挂点(Aider 反馈闭环的本仓等价物) |
| Stop | ✅ | "结束前跑一遍测试/提醒"类收口自动化 |
| UserPromptSubmit | ❌ v1 不做 | 唯一在 UI 层的事件,REPL/TUI 两个入口会造出第二口径;等真实诉求再统一设计(候选池) |
| prompt/agent 型 hook | ❌ | 会调模型,费用与复杂度跳档;命令型已覆盖确定性场景 |
| async hook | ❌ | 异步结果要"下一轮注入",牵动会话协议;v1 同步+超时 |

**与权限门的关系(刻意的安全性质)**:PreToolUse hook 排在权限裁决**之后**——
hook 只能**加限制**(阻断),永远不能**放行**本该询问的操作。否则一个被提示注入的
hook 就成了权限门的后门。

## 3. 配置与执行口径(定稿)

- 配置位置:既有 settings.json(`~/.jcc/` 全局 + `<cwd>/.jcc/` 项目,两层合并,先全局后项目):
  ```json
  {"hooks": {"PreToolUse": [{"matcher": "Bash", "command": "..."}]}}
  ```
- matcher 是**正则**,对工具名做 `matches()`(全串匹配);空 matcher 匹配全部
- 命令经平台 shell 执行(复用 ShellRunner:Windows PowerShell / POSIX sh -lc),cwd 即项目根
- stdin 注 JSON:`{"event":"PreToolUse","tool":"Read","input":{...},"cwd":"..."}`
- 裁决:**exit 2 = 阻断**(stderr 一行作为理由,转 is_error tool_result);
  exit 0 = 放行;其它非零 = 警告放行(hook 自身出错不该卡死工作)
- 超时:`JCC_HOOK_TIMEOUT_MS`(默认 10000),超时强杀并按非零处理
