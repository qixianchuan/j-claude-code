# ADR-011:系统提示词分层组装(System Prompt Layering)

> 状态:已接受(设计)· 2026-09-06
> 关联需求:SRS FR-06(系统提示词)
> 依据:notes/05 §2.9(opencode buildEffectiveSystemPrompt 组装优先级)、notes/26(分层设计)

## 背景

SystemPrompts 现为单块 DEFAULT 文本。官方(参照 opencode)用优先级链组装:
`override > coordinator > agent 定义 > --system-prompt > default > appendSystemPrompt`,
并做动态上下文注入与稳定块缓存。用户需要能用自己的系统提示词覆盖内置默认。

## 决策

1. **jcc 实现三条有效层**(无 override/coordinator/agent 概念,裁剪):
   - **L3** `--system-prompt <file>`:文件存在 → 整体覆盖 DEFAULT(缺失 → 警告退回默认)
   - **L2** `SystemPrompts.DEFAULT`:内置默认(角色 + 工具纪律 + 输出要求)
   - **L1** settings.json `system_append`:追加在系统提示末尾(官方 appendSystemPrompt)
2. **动态上下文注入**:组装时尾部追加 `{cwd, platform, date}` 段,每轮新鲜(notes/05 §2.9)。
3. **纯函数组装**:`SystemPrompts.build(baseOverride, append, cwd, platform, date)` → 单一最终文本;
   无 LLM 调用,便于单测。
4. **不做**:cache_control 分块标记(P2,Anthropic 专属;OpenAI 兼容不可用,记开放项);
   override/coordinator/agent 定义层(单 agent,无对应概念)。

> **演进说明(2026-11-14,第 4 批文档轮)**:上面第 4 条"不做 cache_control"**已被后续轮次推翻**。
> `JCC_PROMPT_CACHE=1` 现已实现 Anthropic 三断点缓存(system / tools / 对话末块),
> 见 `AnthropicProvider.java` 的 `cache_control` 注入、`README.md` 环境变量表、`docs/srs.md` 头部能力面,
> 设计依据 `notes/364`。**只认本补注与源码,不要按上面的「不做」去配或判断开关无效**。
> 另:第 3 条的 `build(..., date)` 5 参签名现为 4 参(`SystemPrompts.build(override, append, cwd, platform)`,
> date 改由内部 `LocalDate.now()`),纯函数性质不变。

## 备选与理由
- 分块 + cache_control(TTFT 优化,notes/05 §2.9):Provider 需支持系统消息块级标记,
  OpenAI 兼容端点不认该字段 → 本轮不做,记 P2。
- --system-prompt 叠加而非覆盖 default:官方 L3 语义是覆盖;用户文件是完整提示 → 覆盖。

## 后果
- Cli 加 `--system-prompt` 旗标;AgentLoop 每轮经 build() 生成 system 消息。
- settings 文件 schema 增 `system_append`(可选)。
- 验收:纯函数单测(无覆盖=default / 有文件=文件内容 / append 追加 / 动态段含 cwd 与 date)。
