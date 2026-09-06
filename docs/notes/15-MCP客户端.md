# 15 · 第十二轮学习:MCP 客户端(协议 spec + 自研决策)

> 学习记录(2026-09-06)
> 目的:v0.3 第一项 —— 实现 MCP 客户端,把外部 MCP server 的工具挂进 AgentLoop。
> 输入来源:MCP 官方 spec(2025-03-26:overview + basic 精读)+ notes/09 §2(Java SDK 结构)。

---

## 1. MCP 是什么(协议层要点)

- 基于 **JSON-RPC 2.0** 的有状态连接;Host(LLM 应用)→ Client → Server
- 三类消息:**请求** {jsonrpc,id,method,params}{响应 {id,result|error}(二选一,错误必带整数 code+message);**通知** 无 id,接收方不得回复
- 批处理(batch 数组):MAY 实现发送、MUST 支持接收 —— 我们 v0.3 不做发送,只跳过数组(或报错)
- 三大服务端特性:resources(上下文数据)/ prompts(模板)/ tools(函数) —— v0.3 只做 **tools**

## 2. 生命周期与消息序列(握手)

```
client → {initialize}                      protocolVersion + capabilities{clientInfo{name,version}}
server → {result: protocolVersion, capabilities, serverInfo}
client → {notifications/initialized}       通知(无 id,无需回执)
client ↔ {ping} {tools/list} {tools/call}  常规请求
```

- 版本协商:客户端送自己支持的版本,服务端回它选的版本(可能降级);我们送 2025-03-26
- tools/list → result.tools: [{name, description?, inputSchema(JSON Schema), annotations?}]
- tools/call {name, arguments} → result: {content:[{type:"text",text}...], isError?, structuredContent?}
  isError=true 表示执行失败(类比我们的 tool_result is_error)

## 3. 传输层(我们做 STDIO)

- **stdio 传输**:每条 JSON-RPC 消息 = **一行**(LSP 风格简化版,无 Content-Length 头);
  子进程 stdin=请求、stdout=响应,stderr 留给服务端日志;凭据从环境继承(官方:stdio SHOULD NOT 走 HTTP auth)
- 备选传输:streamable HTTP / SSE / WebSocket(v0.3+ 再评)
- 进程生命周期:客户端发起子进程 → 单实例复用 → 退出时 destroy

## 4. 安全(官方强制,正好映射我们的权限门)

| 官方原则 | 对应实现 |
|---|---|
| 调用任何工具前须获**用户明确同意** | MCP 工具 readOnly=false → 权限门第 6 步 ASK → approver |
| 工具描述视为不可信(防 prompt 注入) | 描述原样透传,不信任其语义 |
| 客户端不应把用户数据默示暴露给 server | 我们只把工具参数转发,不做资源/采样 |

## 5. 自研 vs 引 Java SDK(决策,notes/09 §2 对照)

| 方案 | 优点 | 缺点 |
|---|---|---|
| 引 `io.modelcontextprotocol.sdk` | 协议全覆盖、conformance 40/40 | 依赖 Reactor/Jackson3,NFR-7 依赖最小被打破;内部异步流,与我们同步 loop 对接成本高 |
| **自研最小 stdio 客户端** | 零依赖、几十行 JSON-RPC 帧;同步对接自然;协议面窄(tools) | 只支持 tools 子集;无 conformance |

**决策:自研**(NFR-7 依赖最小 + "灵魂很小"的建筑哲学;协议面我们只消费 tools/list + tools/call)。

## 6. 设计(对照协议落成组件)

| 组件 | 职责 | 协议依据 |
|---|---|---|
| Transport(接口) | send(line)/receiveLine()/close();stdio 实现 = ProcessBuilder 子进程 | §3 stdio |
| JsonRpcClient | id 递增、请求←响应关联、忽略通知/无关 id、error→异常 | §1 消息 |
| McpClient | connect(initialize+initialized)→listTools→callTool;版本协商;失败→可读错误不崩 | §2 生命周期 |
| McpTool | Tool 适配:spec 取自 inputSchema;invoke→tools/call→文本结果;readOnly=false(默认 ASK) | §4 安全 |
| McpConfig | 读 `<cwd>/.mcp.json`(生态约定,Claude Code 同款):{mcpServers:{name:{command,args}}} | 生态配置 |
| Cli 接线 | 交互/resume 启动时连 server 并注册工具;退出统一 close;单 server 失败警告跳过 | §3 进程生命周期 |

## 7. 落地映射(→ SRS v0.9 / ADR-006)

- SRS:FR-50(配置)/FR-51(JsonRpc+stdio)/FR-52(工具适配与权限)/FR-53(生命周期与容错)
- ADR-006:自研最小客户端决策 + 协议版本与工具子集范围