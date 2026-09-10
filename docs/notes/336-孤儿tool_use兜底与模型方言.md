# 336 - 孤儿 tool_use 兜底 + 新模型方言(soloncode-ref 精读 + review 收口)

> 阶段三 轮4。两个来源:①外部 review 的 P1「孤儿 tool_use 致会话永久 400」(经核实现仍开着);
> ②soloncode-ref 的 `config/models/ModelsAdapterManager` 与 `ReasoningSupportUtil`。

## 1. 孤儿 tool_use:一个"看起来跑完了"的死锁

`AgentLoop` 的出口判断是 `if (!turn.wantsToolUse() || turn.toolUses().isEmpty())`。
**只要停因不是 `tool_use`,就直接返回** —— 但此时本轮可能**确实产出了 tool_use 块**
(流被截断 EOF、`max_tokens` 截断、OpenAI 兼容后端 `finish_reason` 标错都会造成这种不一致)。

后果不是报错,而是**下一次请求必 400,且重试无用**:assistant 消息已带着 tool_use 落盘,
却没有配对的 tool_result,模型侧直接判定消息序列非法。会话就此永久卡死,连 `--resume` 都救不回来。

`max_turns` 分支早就处理过同款问题(notes/32 D5),但**这条路径漏了**。

**修复**:抽出 `backfillOrphanToolResults(turn, reason)`,在返回前补一批 `is_error` 的
tool_result;并且**必须在 `drainSteersAsQueued()` 之前**——插话落盘是 user 消息,
若先落插话,tool_result 就不再紧贴 assistant(消息序列仍然非法)。

## 2. 新模型方言:换模型就用不了

OpenAI 推理系模型(o1/o3/o4、gpt-5 及以后)**不接受 `max_tokens`**,必须写
`max_completion_tokens`,否则请求直接 400。用户视角是"换了个新模型就用不了",
报文只说参数错误,不容易联想到是**参数名**的事。

| soloncode-ref 概念 | 本项目对应 |
|---|---|
| `ModelsAdapterManager` 的方言适配 | `ModelDialect`(纯函数 + 测试接缝,不引入适配器框架) |
| `ReasoningSupportUtil` 的推理强度 | `JCC_REASONING_EFFORT`(仅在支持且显式配置时发送) |

**判定口径**:取模型名最后一段(去 `vendor/` 前缀)做前缀匹配,命中 `o<数字>` 或 `gpt-5` 家族
即用新字段。刻意保守——**不吃 `gpt-4o`**(它仍走 `max_tokens`),也不吃 `opus`(首字母 o 但次位非数字)。

**逃生口**:`JCC_OPENAI_TOKEN_FIELD=max_tokens|max_completion_tokens`。
自建网关可能两者都收,或未来模型命名变化——**写错值时回落到按模型判定**,不因配错把请求搞成 400。

## 3. 刻意取舍

- 孤儿兜底**不重试工具**:本轮停因异常,重试等于赌同一条件不再出现;交给用户/上层决定重发
- 兜底文案要**自解释**(为什么没执行 + 怎么办),否则模型只会重复同一个调用
- 不做"完整方言适配框架":本仓零依赖,且真实痛点只有 `max_tokens` 这一个

## 4. 验收

- 停因 `end_turn` + 含 tool_use → 会话里必须有配对 `is_error` tool_result(不变量断言:
  遍历全部消息,任何一个 tool_use 都能找到配对结果)
- **反向断言**:纯文本回复不得被塞入任何 tool_result(兜底逻辑不能误伤正常路径)
- `gpt-4o`/`claude-*`/`deepseek-*`/`opus`/空串 → 继续 `max_tokens`;
  `o1/o3/o4-mini/gpt-5/vendor/gpt-5-nano/O1-MINI` → `max_completion_tokens`
- `applyTokenLimit` 断言"推理系模型请求体里**不得同时出现** `max_tokens`"(否则仍 400)
- +9 用例(ModelDialectTest 7 + AgentLoopOrphanToolUseTest 2)
