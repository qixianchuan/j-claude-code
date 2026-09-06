# ADR-001:消息/会话数据模型(Provider 中立)

> 状态:已接受 · 2026-09-06
> 关联需求:SRS FR-01/FR-04/FR-05/FR-40
> 依据:notes/01 §2(消息生命周期)、notes/02 §D、notes/03 §4;SRS v0.2(多 provider 已确认)

## 背景

开发早期草稿把 `Message.toJsonNode()` 直接做成 Anthropic API 形态并在 JSONL 落盘。
SRS v0.2 确认 **v0.1 即做多 provider 抽象**(FR-40:Anthropic + OpenAI 兼容),若继续
"内存/落盘都绑定一家 API 形态",切 provider 时历史会话将不可重放,压缩与估算也得为
每种形态各写一遍 —— 违反 NFR-6(依赖单向、可维护)。

## 决策

1. **内部消息模型 Provider 中立**,只保留两家协议的交集:
   - `Message { Role role; List<ContentBlock> content }`,role 仅 `user|assistant`
   - `ContentBlock`(sealed):`Text` / `Thinking`(预留,可空实现)/
     `ToolUse(id, name, input)` / `ToolResult(toolUseId, content, isError)`
   - 模型的 thinking、OpenAI 的 tool_calls 等协议差异**一律在 Provider 适配器层转换**,
     不进内部模型(与 ADR-002 配合)。
2. **会话 JSONL 落盘 = 中立模型序列化**(role + content,自描述),每消息一行;
   文件头第一行写 `{"type":"session_meta","sessionId":…,"provider":…,"model":…,"cwd":…,"createdAt":…}`。
   - 回放:读 meta → 按当时 provider/model 重建会话;正文不需懂协议细节。
   - 顺序约束:role 必须 user/assistant 交替,`tool_result` 只能出现在 user 消息内
     (由 loop 组装层保证,落盘前校验 NFR-4)。
3. **持久化时机**(沿用草稿与 notes/01 §7):每条消息先追加 JSONL,再进入下一轮 API 调用
   —— 中途崩溃不丢已发生的事实,resume(FR-05)可以重放。
4. 存储位置:`~/.jcc/projects/<cwd 归一化>/<sessionId>.jsonl`(FR-04 原文)。

## 备选与理由

- **直接存各家 API 形态**(官方 Claude Code 单 provider 的做法,notes/01 §7):
  v0.1 双 provider 即出现两种"方言"历史,不可行 → 拒绝。
- **用 SQLite/事件源**(opencode V2 的做法):v0.1 单机单会话,JSONL 足够且人可读可校验
  (SRS A3 要求人工可校验)→ 暂缓,记入远期。

## 后果

- Provider 适配器需要双向转换(内部 ↔ 协议),翻译逻辑集中在 adapter,可单测(SRS A6)。
- 压缩/估算消费中立模型,一次实现两家通用(ADR-004)。
- 现有草稿代码需按此重构:去掉 `Message.toJsonNode()` 的协议耦合,把 Anthropic 序列化
  移入 AnthropicProvider(任务 #5)。

## 待确认细节
- session_meta 是否含成本/usage 累计字段(v0.2 需要时加,JSONL 向后兼容加字段即可)。
