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
4. **不做**:GET 长连推送流(我们只消费 tools,服务器主动推送非必需;需要时 v0.4)。
   范围克制,对齐 NFR-7。

> **修订(2026-09-06,round 23,notes/23)**:GET 长连推送流学习结论 —— spec 允许 server 在
> POST 的 SSE 响应流内先发 notifications/requests 再发 response。原实现"读首帧即返回"
> 会把通知当 response 交给上层(JsonRpcClient 因 id 不匹配死循环等,而 POST 流已读完关闭)。
> 修订:POST SSE 流改为**读完整流,返回 id 匹配的 response;通知/无关消息跳过(日志)**;
> server 发完 response 即关流(客户端自然读到流尾)。GET 下行长连(server 主动推送)与
> resume/Last-Event-ID 仍不做,记开放项(官方 MAY)。
> 5. **旧 HTTP+SSE 兼容**:HttpTransport 内部双模式(NEW/LEGACY)。连接时先按新协议
>    POST Initialize:成功 → NEW(现状逻辑);400/404/405 → GET 同一 URL 等 SSE `endpoint`
>    事件(首个事件 data = 发消息 URI)→ LEGACY:send=POST 到 endpoint、receiveLine=同步
>    读 GET SSE 流的下一个 `message` 事件。只认 400/404/405 为降级信号(401/403/5xx 直接报错)。
>    无会话头(旧协议本无)。重连/Last-Event-ID 不做(断流报错,上层重连)。
5. **配置**:`.mcp.json` server 项扩展 `{"command":"...", "args":[...]}`(stdio,缺省)
   或 `{"url":"https://...","headers":{...}}`(http);McpConfig 解析两者。
6. **安全**:仅允许 https/本地信任 URL;`headers` 支持简单 API key 头;不向 server
   暴露多余本地数据(与 ADR-006 §4 一致)。

## 备选与理由
- 引官方 Java SDK 支持 Streamable HTTP:仍需 Reactor 依赖,与 NFR-7 冲突;HTTP 客户端
  语义(单 POST + 读帧)用 java.net.http 足够,自研成本低 → 维持自研。
- GET 长连推送:官方仅 MAY 提供,消费 tools 的客户端用 POST 同步往返即可 → v0.3 不做;
  round 34 补充实现(见下方更新),消费侧仍以 POST 同步为主。

## 后果
- 新增 2 个文件(HttpTransport、SseFrameParser)+ McpConfig/McpClient 小幅扩展;
  jar 体积基本不变(java.net.http 内置)。
- HttpTransport 演进为双模式(NEW/LEGACY),内部切换;SseFrameParser 复用。
- HTTP 传输的工具权限语义与 stdio 相同(McpTool readOnly=false → ASK)。
- 验收:SSE 帧解析单测;HttpTransport 用本地假 server(com.sun.net.httpserver)集成测
  (NEW + LEGACY 双路径);真机连一个公开 MCP server(若网络允许)。

> **2026-09-07 round 34 更新(notes/35)**:GET 下行长连(开放项落地)。
> 决策:
> 1. NEW 模式 initialize 握手成功后可选开 GET SSE 流(`Accept: text/event-stream`),
>    接收 server 主动 requests/notifications,解析后入**推送队列**(notes/35 D1/D2)。
> 2. GET 非 2xx(405/404 等)→ 关流置 null,静默降级纯 POST(notes/35 D4)。
> 3. 可配开关:`JCC_MCP_GET_STREAM=0` 关、默认开(notes/35 D5)。
> 4. 不做:`Last-Event-ID` 重放(断线按新会话)、下行 response 处理(GET 流不传 response)、
>    后台线程阻塞等待(避免线程泄漏,队列空返回"暂无推送"占位,notes/35 D6)。
> 5. 上游 McpClient 消费推送(处理 server 主动请求)记录开放项,本轮只做到"入队可查询"。
