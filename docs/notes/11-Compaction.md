# 11 · 第八轮学习:上下文压缩(Compaction)

> 学习记录(2026-09-06)
> 目的:为 v0.2 compaction 实现做前置学习

---

## 1. Compaction 是什么

Claude Code 的上下文窗口有限(200K tokens)。长对话会填满窗口,导致模型无法继续工作。
Compaction = 在窗口接近上限时,把**旧的对话历史压成摘要**,腾出空间让对话继续。

**核心原则(来自 notes/05b + notes/03)**:
1. 摘要 = 交接文档(目标/状态/阻塞/下一步/文件),不是聊天流水账
2. 压缩调用**不给工具**(tools=[])
3. 保留最近窗口原样,只总结旧段
4. 失败要优雅跳过,不崩
5. 压缩点作为会话结构的一部分,支撑 resume/fork

## 2. 五层压缩架构(notes/02/05b)

| 层 | 机制 | 成本 |
|---|---|---|
| apiMicrocompact | 服务端 cache_edits 编辑,本地不改 | 零 |
| microCompact | 客户端清工具结果内容(超时/缓存两条路径) | 几乎零 |
| autoCompact | 阈值触发→调 full compaction | 一次 LLM 调用 |
| compact | LLM 生成摘要→插入会话 | LLM 调用 |
| sessionMemoryCompact | 会话记忆段总结(可选) | 小 LLM 调用 |

**v0.2 我们要做的**:microCompact(清工具结果) + autoCompact + compact(全量总结)。
apiMicrocompact 是服务端特性,不做。sessionMemoryCompact 是高级特性,不做。

## 3. autoCompact 触发逻辑(notes/05b + PDF)

```
有效窗口 = contextLimit - reserved(20,000 token)
如果 估算token > 有效窗口:
  → 触发 autoCompact
```

**阈值分级**(PDF ch19.1):
- ok: <60% 窗口
- warning: 60-80%
- critical: >80%,准备压缩
- over_limit: 超过有效窗口,必须压缩

**CLAUDE_CODE_AUTO_COMPACT_WINDOW=20000** —— 与 opencode V2 的 buffer 20k 一致(两套独立实现收敛!)。

## 4. compact 详细流程

```
1. findCompactionBoundary(messages)
   → 不在工具调用中间截断
   → 保留最近 N 轮(避免丢失重要上下文)
2. recentMessages = messages.slice(boundary)
   toCompress = messages.slice(0, boundary)
3. generateSummary(toCompress, model, systemPrompt)
   → tools=[] → NO_TOOLS_PREAMBLE(禁止总结模型调用工具)
   → 输出:摘要(交接文档格式)
4. compactedMessages = [summaryMessage, ...recentMessages]
5. 发出 CompactBoundaryMessage 标记
```

**摘要模板**(opencode V2,notes/03):
```
## Objective — 用户在达成什么
## Important Details — 约束/偏好/决策/关键事实
## Work State
  ### Completed — 已完成的工作
  ### Active — 正在做的事
  ### Blocked — 阻塞项
## Next Move — 立即要做的事
## Relevant Files — 路径 + 为什么相关
```
规则:保留精确路径/符号/命令/错误串;不提压缩过程。

**Claude Code 的摘要**(PDF):作为 system message 前置(不是插进消息数组)。

## 5. microCompact(轻量压缩)

**不需要 LLM 调用**:直接把旧工具结果的内容替换为空。
```
tool_result.content → "[Old tool result content cleared]"
```
- 两种路径:缓存版(API cache_edits)和基于时间版(直接替换)
- 好处:清工具结果能腾出大量空间(工具输出往往很长),且几乎零成本
- v0.2 实现:遍历 messages,对超过阈值时间的 tool_result 执行 content 替换

## 6. 对 v0.2 实现的决策

| 决策 | 选择 | 理由 |
|---|---|---|
| 触发时机 | 每轮结束后检查 token 估算 | 简单;不需要定时器 |
| microCompact | 先做:清旧工具结果 | 低成本,效果大 |
| full compact | 后做:LLM 生成摘要 | 成本高,但需要 |
| 摘要格式 | 五段式交接文档(opencode 风格) | 通用;让下一个 agent 能接续 |
| 保留窗口 | 20000 token(可配) | 与 claude/code/opencode 一致 |
| 失败处理 | 跳过+日志;不崩 | notes/03:失败跳过不崩 |
| 实现位置 | AgentLoop 里加 ContextManager | 与 PDF ch4 的流程一致 |

## 7. 实现计划

| 组件 | 文件 | 优先级 |
|---|---|---|
| TokenEstimator | AgentLoop 或独立工具类 | P0(已部分实现) |
| microCompact | new MicroCompactor.java | P0 |
| full compact | new AutoCompactor.java | P0 |
| compact 触发 | AgentLoop 每轮后检查 | P0 |
| 摘要 prompt | SystemPrompts 里加 | P0 |
| 微压缩边界标记 | JSONL 多态 Entry(预留) | P2 |
