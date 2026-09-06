# 09 · 第六轮学习:Java 生态模式

> 学习记录(2026-09-06)
> 目的:从 Java 生态中找可借鉴的模式(function calling / MCP / error handling)

---

## 1. LangChain4j function calling(工具调用)

**核心抽象**:
- `@Tool` 注解标记 Java 方法为工具;框架自动生成 JSON Schema
- `@Tool` + `@P`(参数描述) → 工具名/描述/参数/类型推导全自动
- 工具注册后,LLM 按需选择调用;Java 侧执行并返回结果

**Schema 生成(最值得学的)**:
```java
@Tool("计算两数之和")
double sum(double a, double b) { return a + b; }
// 自动生成: { name:"sum", description:"计算两数之和",
//   parameters:{ type:"object", properties:{ a:{type:"number"}, b:{type:"number"} }, required:["a","b"] } }
```
- `@P("描述")` 重命名参数
- `@P(required=false)` 或 `Optional<T>` 标记可选参数
- 复杂类型 POJO → 嵌套 JSON Schema

**对我们的启发**:
- 我们用 `record ToolSpec(name, description, parameters)` 手动构建 Schema → 可参考 LangChain4j 的注解驱动模式,用 `@Tool` + `@P` 自动生成 JSON Schema
- v0.3+ 可以实现:Java 注解 `@Tool` → 运行时反射提取 name/description → Jackson 序列化 parameters → 自动填充 ToolSpec

**错误处理模式(LangChain4j)**:
- LLM 可能忽略 `required` 参数 → 原始值传 null/primitive 触发 `ToolArgumentsErrorHandler`
- `@P(defaultValue="...")` 提供默认值防 null
- 2.0 计划统一验证所有 required 参数

---

## 2. MCP Java SDK

**结构**:
```
mcp-core/            # 协议抽象(Transport/Server/Client)
mcp-json-jackson2/   # Jackson 2.x JSON 序列化
mcp-json-jackson3/   # Jackson 3.x
mcp/                 # 顶层依赖
mcp-test/            # 测试工具
conformance-tests/   # 协议一致性测试
```

**关键设计决策**:
- **JSON 序列化**:Jackson 抽象层(mcp-core 定义接口,mcp-json-jackson3 提供默认实现)—— 与我们用 Jackson 的方向一致
- **编程模型**:Reactive Streams + Project Reactor 作为内部实现,对外暴露同步门面
- **为什么用 Reactive Streams**:MCP 协议是双向异步的(多路 in-flight 请求/通知/STDIO 流/SSE),CompletableFuture 不够用
- **同步门面**:简单场景不需要 Reactive,直接 blocking 调用;复杂场景才用异步流
- **可观测**:SLF4J 日志 + Reactor Context 传播

**对我们的启发**:
- v0.3+ 实现 MCP client 时,可以直接依赖 `io.modelcontextprotocol.sdk:mcp` + `mcp-json-jackson3`
- Jackson 抽象层的思路:我们的 JSON 解析全部直接用 Jackson;如果要支持 Jackson 3.x 迁移,可以参考 MCP SDK 的抽象方式
- Reactive Streams vs 同步门面:我们 v0.1 用同步(HttpClient);v0.3 MCP 交互时可以用 Reactive 或简化为回调
- 协议一致性测试:conformance-tests 值得参考 —— 他们跑了 40/40 server 场景,可以作为我们 MCP client 测试的蓝本

**MCP 传输层**:
- 客户端:STDIO(子进程)/SSE/Streamable HTTP/WebSocket
- 服务端:HTTP(SSE)/Streamable HTTP/STDIO
- 授权:OAuth 2.0(Spring AI 扩展支持)

---

## 3. Error Handling 模式(Java 生态共识)

从 LangChain4j + MCP SDK 中提炼的 Java AI 错误处理共识:

| 场景 | 处理方式 | 依据 |
|---|---|---|
| LLM 参数缺失/错误 | ToolArgumentsErrorHandler → 重试或返回错误 | LangChain4j |
| API 速率限制 | 指数退避 + Retry-After | 我们 notes/08 已发现 429 |
| 工具执行异常 | 包装为 tool_result(is_error=true) 回给模型 | notes/02 §D |
| 协议层错误(MCP) | JSON-RPC error code → 语义化异常 | MCP SDK |
| 会话中断(CTRL+C) | AbortController/Thread.interrupt → 安全清理 | 我们 AgentLoop 已实现 |

**对我们的启发**:
- LLM 不可靠的参数:必须做 validateInput(前置校验),不能全信 required
- 重试策略:统一一个 WithRetry 工具类,内置 429/529/网络超时 的退避逻辑
- 会话持久化的错误恢复:写 JSONL 时 IOException → 写到临时文件再 rename(原子写入防半写)

---

## 4. Session 持久化模式(Java 生态共识)

| 项目 | 存储 | 特点 |
|---|---|---|
| 我们 v0.1 | JSONL(`~/.jcc/projects/<hash>/<id>.jsonl`) | 简单,人可读,逐行追加 |
| LangChain4j AI Service | 内存/List | 无持久化(依赖调用方) |
| MCP Java SDK | 无(协议层不存状态) | 状态由宿主管理 |
| Claude Code | JSONL(transcript.jsonl + tool-results/ 外联) | 类似我们,但有多态 Entry |

**差距**:我们 v0.1 缺少的:
1. **resume**:读 JSONL → 重建 messages + 恢复 FileStateCache → 继续对话
2. **多态 Entry**:content_replacement(大文件替换指针)、context_collapse_snapshot(压缩快照) —— v0.2+
3. **原子写入**:IOException 时不丢半写状态 → 临时文件 rename 策略
4. **会话清理**:过期会话删除(磁盘管理)

---

## 5. 落地映射

| 学到的 | 落地位置 | 优先级 |
|---|---|---|
| @Tool 注解驱动 Schema 生成 | ToolSpec 自动化(v0.3) | P2 |
| Reactive Streams / 同步门面 | MCP client 实现(v0.3) | P2 |
| 指数退避重试(429/529) | AnthropicProvider/OpenAICompatProvider | v0.2 |
| 原子写入 JSONL | Session.add() | v0.2 |
| 压缩快照多态 Entry | Session JSONL 格式升级 | v0.2 |
| 权限规则持久化位置 | .jcc/settings.json 项目级 | v0.2 |
