# 10 · 第七轮学习:resume 模式与 token 估算

> 学习记录(2026-09-06)
> 目的:实现 --resume 功能的前置学习

---

## 1. 现有 Session 实现审计

**当前 Session.java 的能力**:
- `create(Path cwd)`:基于 cwd 创建新会话,JSONL 按项目隔离存储
- `add(Message)`:原子写入(tmp + ATOMIC_MOVE),先落盘再返回
- `messages()`:返回不可变消息列表
- 无 resume/从 JSONL 恢复的能力

**JSONL 格式(真实文件审计)**:
```jsonl
{"role":"user","content":[{"type":"text","text":"..."}]}
{"role":"assistant","content":[{"type":"text","text":"..."},{"type":"tool_use","id":"...","name":"Bash","input":{...}}]}
{"role":"user","content":[{"type":"tool_result","tool_use_id":"...","content":"..."}]}
```

- 每行一个独立的 JSON 对象(标准 NDJSON)
- 内容块按 Anthropic API 格式序列化(中立模型 = Anthropic 兼容)
- tool_use 和 tool_result 通过 id 配对

## 2. resume 需要什么

从 Claude Code 的 resume 机制(notes/05b §22)提炼:
1. 读 JSONL → 逐行解析为 Message → 重建 messages 列表
2. 恢复 FileStateCache(对已读文件的 mtime 记录)
3. 重连 Provider + ToolRegistry(但 v0.1 的 registry 是静态的,不需要重连)
4. 将 session ID 传入 AgentLoop,继续对话

**v0.1 resume 的最小实现**:
```java
// Session.add 静态工厂方法:从 JSONL 恢复
public static Session resume(Path transcriptFile) throws IOException {
    // 1. 从文件路径提取 session ID(文件名去掉 .jsonl)
    // 2. 逐行读 JSONL,解析为 Message 列表
    // 3. 重建 Session 对象
    // 4. 不恢复 FileStateCache(v0.1 不需要,因为 Edit 可以先 Read)
}
```

## 3. token 估算

**Claude Code 的做法(notes/05 §2.2)**:
```typescript
function tokenCountWithEstimation(messages: Message[]): number {
    const textLength = extractAllText(messages).length
    return Math.ceil(textLength / 4)  // 约 4 字符 = 1 token(英文)
}
```

**opencode 的做法(notes/03 §1)**:
```typescript
// 粗估:序列化消息 JSON 后按字符数 / 4 估算
const estimate = (value: unknown) => Token.estimate(JSON.stringify(value))
```

**共识**:粗估就够了,不需要精确 tokenizer。4 字符 ≈ 1 token 是广泛接受的经验法则;中文可能 1-2 token/字。

**v0.1 实现**:在 AgentLoop 里加 `estimateTokens(List<Message>)`:
```java
public static int estimateTokens(List<Message> messages) {
    // JSON 序列化后字符数 / 4
    long chars = messages.stream()
        .mapToInt(m -> m.toJsonNode().toString().length())
        .sum();
    return (int) Math.ceil(chars / 4.0);
}
```

## 4. 实现计划

| 组件 | 文件 | 改动 |
|---|---|---|
| Session.resume() | Session.java | 新增静态工厂方法:从 JSONL 重建 |
| CLI --resume | Cli.java | 读取会话列表(扫描 ~/.jcc/projects/) → 让用户选 → 调 Session.resume() |
| estimateTokens | AgentLoop.java | 工具方法,供 token 估算和未来压缩使用 |
| 会话列表 | Session.java | 新增 listSessions(Path cwd):扫描项目目录下的 JSONL 文件 |
