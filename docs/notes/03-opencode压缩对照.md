# 03 · 对照:opencode 的压缩实现 vs Claude Code spec

> 学习记录(2026-09-06)
> 输入来源:
> - opencode(dev 分支)两份实现:
>   - V1:`packages/opencode/src/session/compaction.ts`(608 行)
>   - V2:`packages/core/src/session/compaction.ts`(248 行,effect 生态)
> - 对照基准:docs/notes/02 里 Claude Code 的五层压缩与工具契约

## 1. opencode V2(新版 core)怎么压缩

**触发 `compactIfNeeded`**:
- 估一下 `estimate(system + messages + tools)` 是否 ≤ `context - max(output, buffer)`
- `buffer` 默认 **20000** token 的安全垫;超了就压。配置文件可关(auto:false)
- 另有 `compactAfterOverflow` 供硬溢出场景直接调用

**选段 `select`**:
- 把会话逐条**序列化成纯文本**(角色前缀 `[User]/[Assistant]/[Tool result]` …)
- 从最新一条往回累加估算 token,直到超过 `keep.tokens`(默认 **8000**)→ 切成两段
- `head` = 要总结的旧段;`recent` = 原样保留的最近段
- 序列化时就瘦身:附件 → `[Attached mime: name]`;**工具输出超 2000 字符截断**加 `[truncated]`

**总结 LLM 调用**:
- `tools: []` —— 压缩时**不给总结模型任何工具**(与 Claude Code 的 NO_TOOLS_PREAMBLE 同思路)
- `maxTokens` 上限 4096;失败 → 返回 false,**跳过这次压缩,不崩**
- 摘要不是自由发挥,是**严格模板**(见下),输出固定 Markdown 结构

**摘要模板 = "交接文档"**,核心是让另一个 agent 能接着干:
```text
## Objective          —— 用户在达成什么(一两句)
## Important Details  —— 约束/偏好/决策与原因/关键事实(没有就 "(none)")
## Work State
   ### Completed     —— 已完成、已验证的事实、改动
   ### Active        —— 正在做的事、半成品
   ### Blocked       —— 阻塞项、失败的命令、未知
## Next Move          —— 1. 立即要做的事 2. 下一步
## Relevant Files     —— 路径 + 为什么相关
规则:保留精确的路径/符号/命令/错误串;不提"上下文被压缩了"
```
- 有旧摘要时走**合并更新模式**(prior-summary + conversation → 新摘要;冲突时 conversation 赢)
- 压缩事件(Started/Ended + 摘要 + recent tail)发布为 SessionEvent,循环继续

## 2. opencode V1(旧版)里多出来的机制

V1 在 select/process 之外还有 **prune(剪枝)** —— 与 Claude Code 的"微压缩/清工具结果"是同一个思路:

- **`prune`**:从最新往回走,**保护最近 2 个回合**不被清;从旧消息里挑已完成、非保护名单(PRUNE_PROTECTED_TOOLS)的工具输出,把 `part.state.output` 清掉并打 `time.compacted` 标记(序列化时显示 `[Old tool result content cleared]`)
- 累积预算 = `preserveRecentBudget`:保留尾部 ≈ **usable 上下文的 25%**(有上下限钳制),可用 `tail_turns` 按回合数保留
- `splitTurn`:预算不足整回合时,**允许在回合中间切分**,保证尾段尽量长
- 对每个待压回合的 token 估算**惰性执行**(只算要保留的尾段,成本与会话长度成正比)
- 之前已有压缩时,`completedCompactions` 找出历史所有压缩点,新摘要只总结"上次压缩之后 + 未被隐藏的部分",旧摘要链式并入
- **防呆**:总结结果 `"compact"`(context 溢出)→ 置 `ContextOverflowError` 并 stop —— 相当于 Claude Code 的 thrashing 报错;溢出且带大附件时走 overflow 分支:压缩并**摘掉媒体**,必要时重放用户消息
- 压缩产物是**会话结构的一部分**:user 消息上挂 `compaction` part + 一条 `summary:true` 的 assistant 消息 → resume/fork/UI 都能回溯
- 压缩用独立的 `"compaction"` agent(可配不同模型),插件可注入/替换压缩 prompt

## 3. 对照表:两套独立实现,殊途同归的部分

| 维度 | Claude Code(spec) | opencode |
|---|---|---|
| 分层 | 5 层(服务端 cache_edits / 清工具结果 / 90% 触发 / 全量总结 / 会话记忆) | 2 级:prune(≈清工具结果)+ compact(≈全量总结);无服务端层(它就是宿主) |
| 触发 | autoCompact 阈值,默认窗口 90% | 估算超 `context - buffer(20k)`;overflow 硬触发 |
| 尾段预算 | 部分压缩保留最近消息(数值未公开) | `keep.tokens=8k` 或 usable×25%,可 mid-turn 切分 |
| 摘要前处理 | 输出太大落盘给路径 / 工具结果可被清 | 序列化截断 2000 字符 + 附件占位符 + 清结果标记 |
| 总结调用 | 禁止工具(NO_TOOLS_PREAMBLE) | `tools: []`、maxTokens 4096、失败跳过不崩 |
| 模板 | `<compact_summary>` 合成消息 | Objective/WorkState/NextMove/Files 交接模板 |
| 抖动防护 | 几次失败后报错停止 | context 溢出 → error + stop |
| 消息结构 | CompactBoundaryMessage | user[compaction part] + assistant[summary] |

**共同本质(抄作业点)**:
1. 摘要 = **交接文档**(目标/状态/阻塞/下一步/文件),不是聊天流水账
2. 压缩调用**不给工具**
3. **保留最近窗口原样**,只总结旧段;路径/符号/命令/错误串必须保真
4. 喂给总结模型前先**序列化瘦身**(附件占位、超长截断)
5. 失败要**优雅跳过**,循环压缩要**防呆**(溢出即停)
6. 压缩点是**会话数据模型的一部分**,支撑 resume/fork/UI

## 4. 对我们 Java 版压缩的启示(v0.2 可用)

- 触发器:粗估(消息序列化后估算)超 `context - 安全垫` 即压 —— 不必精确算
- 结构:序列化全会话 → 从新往旧累加预算 → head 总结 + recent 原样保留
- 总结:同一个无工具 LLM 调用,套用上面的交接模板(可以直接翻译成中文版或保留英文)
- 首次做:**不做 prune 微压缩也行**,先做全量总结 + 保留 recent;prune 是优化不是必需品
- 摘要消息要能被会话 JSONL 记录与重放(为 --resume 打底)

## 下一步

- [ ] (可选)对照 opencode 的 tool registry / authorize 权限钩子 与 aider 的补丁格式 —— 见 PLAN
