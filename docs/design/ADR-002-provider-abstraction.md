# ADR-002:Provider 抽象与适配(Anthropic + OpenAI 兼容)

> 状态:已接受 · 2026-09-06
> 关联需求:SRS FR-40/FR-41/FR-42/FR-43
> 依据:notes/01 §2、notes/03 §3(工具禁止等通用行为);SRS v0.2(多 provider 立即做)

## 背景

SRS FR-40:v0.1 就要求 Provider 抽象层,首批两个适配器:
Anthropic Messages API(流式)与 OpenAI 兼容 API(可接 deepseek / 本地 Ollama 等)。
现有草稿 `AnthropicClient` 是直连单家形态,需重构进适配层。

## 决策

1. **面向 loop 的唯一接口**(loop 不感知协议):
```java
interface ChatProvider {
    ProviderInfo info();                       // id / 展示名
    AssistantTurn stream(TurnRequest req, Listener listener); // 失败抛 IOException
}
record TurnRequest(String system, List<Message> messages, List<ToolSpec> tools, int maxTokens) {}
// AssistantTurn 已是中立形态:blocks + stopReason(见 ADR-001 / llm.AssistantTurn)
```
2. **两个适配器**:
   - `AnthropicProvider`:复用草稿已跑通的 SSE 解析(content_block_start/delta/stop 累积,
     tool_use input 分片拼 JSON),仅把输出转中立模型;协议序列化从 Message 移入此处。
   - `OpenAICompatProvider`:`POST {baseURL}/chat/completions`(stream);
     messages:system 提示作为首条 system 消息;`tool_use` ↔ `tool_calls`(function call),
     `tool_result` 回填为 `role:"tool"` 消息(tool_call_id 对应);
     工具定义统一发 **JSON Schema**(两家都原生支持);finish_reason `tool_calls` →
     停因 `tool_use`;`stop` → `end_turn`。不支持 thinking → 忽略。
3. **工厂与选择**:按配置选 provider,读取顺序 = CLI 参数(--provider/--model)>
   环境变量(`JCC_PROVIDER=anthropic|openai`、各家 `ANTHROPIC_API_KEY`/`OPENAI_API_KEY`+
   `OPENAI_BASE_URL`+`OPENAI_MODEL` 等)> 默认 Anthropic。
   密钥只从环境变量读(FR-42/NFR-3),绝不进参数/文件。
4. **工具协议差异集中处理**:两家工具 schema 均为标准 JSON Schema,
   `ToolSpec`(name/description/parameters JSON Schema)作为适配器入参,不引入第三方 schema 语言。

## 备选与理由

- **只做 Anthropic、留接口后补**:与用户拍板的 FR-40 冲突 → 拒绝。
- **引 LangChain4j/Spring AI 抹平差异**:NFR-7 依赖最小、NFR-6 可控;自研适配器 v0.1 仅两家、
  差异面小(消息映射 + 流解析),学习价值也高(本项目即"复刻 loop"的学习项目)→ 暂不引。

## 后果

- loop、压缩、会话全部只依赖 `ChatProvider`,切 provider 不影响业务层(SRS A6 验收直接可测)。
- Anthropic SSE 解析、OpenAI chat completions 解析均需单元测试(用录制好的流样本,不依赖真实网络)。
- 不支持流式的端点走非流式降级(FR-43,P1;v0.1 两家都支持 stream,不做降级)。
- 网络差异(超时/重试)在适配器内各自处理,loop 只看到统一异常(NFR-4)。

## 开放问题
- OpenAI 兼容端工具调用稳定性参差(有的模型不会用工具):v0.1 记录、不特判;
  必要时 `--no-tools` 关工具给纯问答用(P1)。

> **2026-09-07 更新(round 30 规划,notes/32)**:错误处理与重试。
> 现状三条缺陷:①WithRetry 零调用,429/529 直接失败;②SSE error 帧被静默跳过,重试判定无结构化信息;
> ③max_turns 退出后孤立 tool_use 下一轮必 400。
>
> 设计决策(notes/32 D1~D7):
> 1. 引入 `HttpStatusException extends IOException`,承载 `statusCode` + `headers`(含 `Retry-After`);
>    WithRetry.shouldRetry 改用 statusCode+类型判定替代消息串匹配。
> 2. 两个 Provider 改抛 `HttpStatusException`(>=300 时解析 JSON error body + 读 Retry-After 头);
>    重试封装在 Provider 层或包装层,AgentLoop 不感知。
> 3. SSE error 帧处理:AnthropicProvider consumeSse 遇 error 帧,若流末无有效 content →
>    作为 `HttpStatusException` 抛出;OpenAI chunk 含 error 字段 → 同理。
> 4. max_turns 退出前,补 is_error tool_result 进 session(孤立 tool_use 修复)。
> 5. 范围:重试 429/529/500-504+网络错误;不重试 401/403/422/400;Retry-After 支持秒数/日期两种格式。
> 6. 测试:JDK HttpServer 模拟,覆盖各状态码 + Retry-After + SSE error 帧 + 孤立 tool_use。
