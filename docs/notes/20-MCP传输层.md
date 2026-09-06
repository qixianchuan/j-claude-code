# 20 · MCP 传输层精读(多传输支持设计与范围)

> 学习记录(2026-09-06)
> 目的:扩展 ADR-006 的 stdio-only 客户端到多传输(Streamable HTTP),先学透 spec 再设计。
> 输入来源:MCP 官方 spec(2025-06-18 transports 章)+ ADR-006 现有实现审计 + opencode 仓库对照。

---

## 1. 官方 spec:三种传输定位(2025-06-18)

| 传输 | 定位 | 帧格式 | 我们现状 |
|---|---|---|---|
| **stdio** | 客户端拉起子进程,双向管道 | 每行一条 JSON-RPC,无内嵌换行 | ✅ ADR-006 已实现(零依赖) |
| **Streamable HTTP**(新) | 独立 HTTP 进程,POST/GET 单端点 | HTTP POST 发消息;响应可为 `application/json` 或 SSE(`text/event-stream`) | ❌ 本次目标 |
| HTTP+SSE(2024-11-05 旧) | 双端点(sse + messages) | GET 开 SSE 流 + POST messages | 不做新实现;兼容见 §2 |

**关键结论**:MCP 官方只定义两个标准传输(stdio + Streamable HTTP)。旧 HTTP+SSE 已废弃。所以"多传输"的正确目标 = **stdio(已有)+ Streamable HTTP(新)**。

## 2. Streamable HTTP 协议要点(客户端视角)

### 2.1 发消息(全走 POST,每次一条)
- **POST /mcp**(单一 MCP endpoint),body = 单个 JSON-RPC request/notification/response
- 必须带 `Accept: application/json, text/event-stream`
- 响应分三种:
  - request → SSE 流(先发通知/请求,最后必有该 request 的 response,然后 SHOULD 关流)
  - **或** request → 单 JSON object(`Content-Type: application/json`)
  - notification/response → `202 Accepted` 无 body
- 断连 ≠ 取消:要取消显式发 `CancelledNotification`

### 2.2 收服务器消息(GET 开流,可选)
- `GET /mcp` + `Accept: text/event-stream` → 服务器可推送无关的 requests/notifications
- 服务器可回 405(不提供推送流)——客户端必须容忍
- 多连接可并行;服务器每条消息只在一条流上发

### 2.3 会话管理(session)
- 握手成功时服务器可在响应头带 `Mcp-Session-Id`
- **之后所有请求必须带该 header**,否则 400
- 服务器可随时终止:带 session 的请求回 404 → 客户端必须重新 Initialize(不带 session)
- 退出时客户端 SHOULD 发 `DELETE /mcp` + `Mcp-Session-Id` 终止会话

### 2.4 协议版本头
- 所有后续请求带 `MCP-Protocol-Version: <协商版本>`(如 2025-06-18)
- 缺失时服务器按 2025-03-26 处理;非法 → 400

### 2.5 向后兼容(旧 HTTP+SSE server)
客户端拿到一个 URL,先 POST Initialize:
- 成功 → 新 Streamable HTTP
- 4xx(404/405)→ GET 该 URL 等 SSE 首事件 `endpoint` → 旧 HTTP+SSE,用返回的 endpoint 继续
**我们 v0.3 只做新传输;旧传输探测留待有真实旧 server 需求时再加。**

## 3. opencode 对照结论(源码检索验证)

**结论:opencode 不自研 MCP 传输——引官方 SDK(@modelcontextprotocol/sdk)。**
证据:仓库 31 个 mcp 相关 ts 文件全是 auth/oauth/catalog/browser/CLI 命令,
无 transport/client 自研实现;core 下只有 config。这与 ADR-006 的"自研 vs 引 SDK"
决策对照一致 —— opencode 选了引 SDK 路线,我们因 NFR-7 依赖最小选了自研。

**对我们的启示**:自研正确但范围必须克制。Streamable HTTP 的自研核心 = HTTP 帧处理 +
SSE 解析 + session header 状态机,不涉及协议语义(JsonRpcClient/McpClient 复用)。

## 4. 设计:扩展 ADR-006 到多传输

### 4.1 抽象现状(ADR-006 已建好接缝)
```java
interface Transport {           // 同步 send/接收(行粒度)
    String sendAndReceiveLine(String jsonRpcLine) throws IOException;
    void close() throws IOException;
}
class StdioTransport implements Transport { ... }   // 已实现
```
JsonRpcClient/McpClient 依赖 Transport 接口 —— **新增 HttpTransport 即可,上层零改动**。

### 4.2 问题:行粒度 vs HTTP 请求粒度
- stdio:一问一答天然同步,行粒度够用
- Streamable HTTP:每次请求独立 POST;response 可能是单 JSON 或 SSE 流(流内消息多条,按空行分帧 `data: {...}`)
- **HttpTransport 需要把"一次 sendAndReceiveLine"实现为:POST 一条 → 等响应 → 若是 SSE 读完整帧取其中 response(或按 event 冒泡)**

### 4.3 范围决策(克制,对齐 NFR-7)

| # | 决策 | 范围 |
|---|---|---|
| D1 | 新增 `HttpTransport implements Transport`,内部 HttpClient + SSE 帧解析 | v0.3 只做 Streamable HTTP 客户端 |
| D2 | session 状态:HttpTransport 内部持有 `Mcp-Session-Id`,握手后自动带;404 → 抛可重连异常(由 McpClient 重新 Initialize) | 会话管理按 spec |
| D3 | 旧 HTTP+SSE 探测(`endpoint` 事件) | **不做**,见 §2.5 |
| D4 | GET 长连推送流 | **不做**(我们只消费 tools,服务器主动推送非必需;需要时 v0.4) |
| D5 | Origin/安全 | 客户端侧无需(那是 server 责任);但 URL 仅 https/信任源,不向 server 暴露多余数据 |
| D6 | 配置 | `.mcp.json` server 项扩展:`{"url": "...", "headers": {...}}`(transport 可缺省=stdio) |
| D7 | 多连接 | 每 server 一个 HttpTransport;连接生命周期同 stdio(启动连、退出关) |

### 4.4 HttpTransport 内部设计
```
sendAndReceiveLine(line):
  1. POST endpoint, body=line, Accept: application/json, text/event-stream
     + Mcp-Session-Id(如有)+ MCP-Protocol-Version(如有)
  2. 响应 202 → 返回 null(notification/response 被接受,无回话)
  3. Content-Type: application/json → body 原样返回(单 JSON-RPC response)
  4. Content-Type: text/event-stream → 逐行读,按 SSE 帧(data: {...} 以空行分隔)
     累积;若含 id 匹配当前请求的 response 返回之;无关通知忽略/回调
  5. 404(带 session)→ 抛 SessionExpired → 上层重新 Initialize
```

### 4.5 SSE 帧解析器(纯函数,可单测)
```
输入:逐行流
事件:空行分隔;data: 行可多行拼接(以 \n 合并);本协议 event 字段通常为 "message"
产出:每次完整 data 载荷(JSON 文本)
```
- 参照我们 AnthropicProvider 的 SSE 解析经验(notes/05),已是第二次写 SSE,可抽公用?——
  不,Anthropic SSE 事件语义不同(data 含 event 类型字段),保持各自独立,不强行抽象。

## 5. 落地映射(→ SRS / ADR)

| 学到 | 落地 | 说明 |
|---|---|---|
| 双标准传输 | ADR-006 修订(或 ADR-009):HttpTransport 范围 | D1~D7 |
| session header 状态机 | HttpTransport 内部 | 404 → SessionExpired → 重握手 |
| SSE 帧解析 | HttpTransport + 独立 SseFrameParser(单测) | 纯函数 |
| 配置扩展 | McpConfig:`url`/`headers` 字段 | transport=stdio 缺省兼容 |
| spec 出处 | SRS FR-51 扩展(transport 可配) | 2025-06-18 spec |
