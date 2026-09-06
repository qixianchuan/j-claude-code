# ADR-009:MCP Streamable HTTP 传输(多传输扩展)

> 状态:已接受(设计)· 2026-09-06
> 关联需求:SRS FR-51 扩展(v0.3+)、ADR-006(stdio 自研基线)
> 依据:notes/20(MCP spec 2025-06-18 transports 精读)、opencode 仓库对照

## 背景

ADR-006 已自研最小 stdio MCP 客户端(零依赖,消费 tools)。现实 MCP server 多为远端
HTTP 服务(如 https://mcp.example.com/mcp),stdio 无法连接。官方 2025-06-18 spec 仅定义
两个标准传输:stdio + Streamable HTTP(旧 HTTP+SSE 已废弃)。故"多传输"目标明确 =
**补 Streamable HTTP 客户端**,stdio 保持默认。

## 决策

1. **新增 `HttpTransport implements Transport`**,复用现有 Transport/JsonRpcClient/McpClient
   接缝(ADR-006 §2 分层),上层零改动:
   - 内部 java.net.http.HttpClient(既有依赖,无新增)
   - 实现 `sendAndReceiveLine(String jsonRpcLine)`:
     - POST 单端点,body = 该行;`Accept: application/json, text/event-stream`
     - 带会话期 header(`Mcp-Session-Id` / `MCP-Protocol-Version`,如有)
     - 202 → null(notification/response 被接受);`application/json` → 原样返回;
       `text/event-stream` → SSE 帧解析,取当前请求的 response
   - 404(带 session)→ 抛 `SessionExpired` → McpClient 重新 Initialize(不带 session)
2. **SSE 帧解析抽独立纯函数 `SseFrameParser`**(可单测):`data:` 行按空行分帧、多行拼接。
   不复用 AnthropicProvider 的 SSE 解析(事件语义不同,notes/20 §4.5)。
3. **会话管理按 spec**:握手响应带 `Mcp-Session-Id` → 后续所有请求带;退出发
   `DELETE` 终止(SHOULD,失败忽略)。
4. **不做**:旧 HTTP+SSE 探测(`endpoint` 事件,遇真实旧 server 再补)、GET 长连推送流
   (我们只消费 tools,服务器主动推送非必需)。范围克制,对齐 NFR-7。
5. **配置**:`.mcp.json` server 项扩展 `{"command":"...", "args":[...]}`(stdio,缺省)
   或 `{"url":"https://...","headers":{...}}`(http);McpConfig 解析两者。
6. **安全**:仅允许 https/本地信任 URL;`headers` 支持简单 API key 头;不向 server
   暴露多余本地数据(与 ADR-006 §4 一致)。

## 备选与理由
- 引官方 Java SDK 支持 Streamable HTTP:仍需 Reactor 依赖,与 NFR-7 冲突;HTTP 客户端
  语义(单 POST + 读帧)用 java.net.http 足够,自研成本低 → 维持自研。
- GET 长连推送:官方仅 MAY 提供,消费 tools 的客户端用 POST 同步往返即可 → 不做。

## 后果
- 新增 2 个文件(HttpTransport、SseFrameParser)+ McpConfig/McpClient 小幅扩展;
  jar 体积基本不变(java.net.http 内置)。
- HTTP 传输的工具权限语义与 stdio 相同(McpTool readOnly=false → ASK)。
- 验收:SSE 帧解析单测;HttpTransport 用本地假 server(com.sun.net.httpserver)集成测;
  真机连一个公开 MCP server(若网络允许)。
