# ADR-006:MCP 客户端 —— 自研最小 stdio 实现

> 状态:已接受 · 2026-09-06
> 关联需求:SRS FR-50~53(v0.3)
> 依据:notes/15(MCP spec 2025-03-26 精读)、notes/09 §2(Java SDK 结构对照)

## 背景

v0.3 要把外部 MCP server(文件系统/数据库/浏览器等)的**工具**挂进 AgentLoop。
选项:引官方 `io.modelcontextprotocol.sdk`,或自研最小子集。

## 决策

1. **自研最小 stdio 客户端,零第三方依赖**(NFR-7 依赖最小 + 同步 loop 自然对接):
   - 协议面只消费 `initialize / notifications/initialized / tools/list / tools/call`(+ error 帧);
   - 不引 Reactor/Jackson3;JsonRpc 消息用既有 jackson-databind 搞定。
2. **分层**:`Transport`(send/receiveLine/close,stdio 或测试内嵌)→ `JsonRpcClient`(id 关联)→
   `McpClient`(握手 + list/call)→ `McpTool`(Tool 适配)。传输可注入,测试用内存通道。
3. **帧格式**:stdio 每行一条 JSON-RPC(无 Content-Length,官方 stdio 传输)。
4. **权限**:MCP 工具一律 `readOnly=false` → 权限门默认 ASK(调用前用户同意,官方安全强制);
   工具描述视为不可信,只透传。
5. **配置**:`<cwd>/.mcp.json`(生态约定格式 `{"mcpServers":{...}}`);缺失→无 MCP,坏文件→警告跳过。
6. **生命周期**:交互/resume 启动时连接注册;headless(-p)不连;会话退出统一 close(先 destroy 子进程)。

## 备选与理由
- 引官方 SDK:协议全覆盖、有 conformance(40/40),但引入 Reactor + Jackson3 依赖,
  内部异步流与我们的同步 HTTP/loop 模型割裂;v0.3 只要 tools 子集,回报不抵成本。
- 做 HTTP/SSE 传输:大部分 server 场景 stdio 已覆盖(且更易本地调试),推后到需要时再评。

## 后果
- MCP 工具数量取决于 server;工具名用 `<server>_<tool>` 防冲突;`/help` 不枚举(由模型按需发现)。
- 只支持 text 内容块结果;structuredContent / 图片等 v0.3+ 按需扩展。
- 连接失败/调用失败 → 可读错误回给模型,不崩(NFR-4 一致)。