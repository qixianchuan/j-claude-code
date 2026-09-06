# 22 · 旧 HTTP+SSE(2024-11-05)兼容探测学习

> 学习记录(2026-09-06)
> 目的:补 HttpTransport 对 2024-11-05 旧协议 server 的兼容(notes/20 §2.5 划到"遇真实旧 server 再补",
> ADR-009 D3 原判不做 —— 用户指示做,本轮收回)。
> 输入来源:MCP spec 2024-11-05 transports 章 + Streamable HTTP 向后兼容章(客户端侧流程)。

---

## 1. 旧 HTTP+SSE(2024-11-05)协议要点

**双端点模型**(与新的单端点 POST 截然不同):
- **SSE endpoint**:客户端 GET 连接,收 server 消息
- **HTTP POST endpoint**:客户端发消息

**连接时序**:
1. 客户端 GET server URL → 开 SSE 流
2. server **MUST** 先发一个 `endpoint` 事件,data = 客户端发消息用的 URI
3. 之后:客户端所有消息 = POST 到 endpoint;server 消息 = SSE `message` 事件(data 即 JSON-RPC)

**安全警告**(server 侧职责):校验 Origin 防 DNS rebinding;本地只绑 127.0.0.1;认证。
→ 客户端侧:与 ADR-009 一致(只连 https/信任源;不暴露多余数据)。

**无会话头**:旧协议无 Mcp-Session-Id(那是 2025-03-26 引入)——旧传输不需要会话管理。

## 2. 客户端探测流程(新协议向后兼容章,官方明文)

客户端拿到一个 URL,不知道是旧 server 还是新 server:

```
1. POST InitializeRequest 到 URL(Accept: application/json, text/event-stream)
   ├─ 成功 → 新 Streamable HTTP(200 + JSON/SSE) → 走现有 HttpTransport 路径
   └─ 失败 400 / 404 / 405 →
        GET 同一 URL(Accept: text/event-stream) → 开 SSE 流
        流内首个事件 = endpoint 事件(data=发消息 URI)
        → 判定:旧 HTTP+SSE → 改用旧双端点继续
```

**关键细节**:
- 只认 400/404/405 三种状态码为"可能是旧 server";其他(5xx/401/403)不是 → 不降级
- GET 时 Accept 只列 text/event-stream(旧 server 不认 application/json)
- endpoint 事件是 SSE 的普通事件,data = URI(不是 JSON,就是 URI 字符串)

## 3. 与现有 HttpTransport 的对接设计

现有 HttpTransport 是"单端点 POST,202→null / JSON→直返 / SSE→读首帧"(ADR-009)。
旧协议需要:
- **发消息**:POST 到 `endpoint`(连接后才知,非启动 URL)
- **收 server 消息**:旧协议里 response 也走 SSE 流(GET 那条);POST 端只收 202/单 JSON
  → 我们的同步模型(JsonRpcClient call = send+receiveLine)需要适配:
  - 旧协议下 POST 之后响应在哪条通道?—— server 处理完 POST,response 发到
    **GET 的 SSE 流**上(event: message)。所以 receiveLine 要读 SSE 流,不是读 POST 响应体!

**设计修正**:
| 场景 | 新传输(现状) | 旧传输(本轮) |
|---|---|---|
| send(line) | 缓存,receiveLine 时 POST | **立即 POST 到 endpoint**(fire),无回话在 POST 响应 |
| receiveLine() | POST 后读响应体(JSON/SSE) | **读 GET SSE 流**的下一个 message 事件 |
| 会话 | Mcp-Session-Id | 无 |
| 握手 | initialize 走同一 POST | initialize 也 POST 到 endpoint |

所以 HttpTransport 需要**两种内部模式**(NEW / LEGACY),按探测结果切换:
- NEW:现有逻辑不变
- LEGACY:启动时 GET 开流(后台线程持续读?或同步按需读)——我们的 loop 是同步一问一答,
  简化:legacy 模式 send=POST(endpoint) 不读回;receiveLine=阻塞读 SSE 流下一个 message。

**线程问题**:GET 的 SSE 流是长连接,需要持续消费。两个方案:
- A. 单线程同步:receiveLine 时阻塞读流(SSE 流保持打开,HttpClient 的 response body 流
  按需 readLine)——POST 由 send 发出,回话稍后从流里读。可行,因为 JsonRpcClient 是
  send→receiveLine 配对;但 receiveLine 时若 POST 还没被 server 处理完,读流会阻塞到
  response 到达。**同步可行**(一问一答)。
- B. 后台线程收流入队列:复杂,不必要。

**选 A**:legacy 模式 = GET 开 SSE 流(存 InputStream/BufferedReader)→ send 即 POST →
receiveLine 从流里 readLine 解析 SSE(message 事件)。

## 4. 范围决策

| # | 决策 | 范围 |
|---|---|---|
| D1 | 探测流程按官方:POST init 成功→NEW;400/404/405→GET 等 endpoint→LEGACY | 全部实现 |
| D2 | LEGACY 传输复用 HttpTransport 类(内部 mode 字段 + endpoint 可变) | 不加新类 |
| D3 | 旧协议收消息走 GET SSE 流(同步 readLine);POST 只发 | 选 A 方案 |
| D4 | endpoint 事件缓存;连接期内复用 | 连接生命周期同 stdio |
| D5 | 其他状态码(401/403/5xx)→ 不降级,直接报错 | 只认 400/404/405 |
| D6 | 无会话头处理(旧协议本来没有) | 天然兼容 |
| D7 | 重连/Last-Event-ID:不做(旧 server 断流直接报错,上层重连) | 范围克制 |

## 5. 落地映射(→ SRS / ADR)

| 学到 | 落地 |
|---|---|
| 探测三态(成功/400-404-405/其他) | HttpTransport.connect 静态工厂:先 NEW 尝试,失败按状态码降级 LEGACY |
| endpoint 事件 | SseFrameParser 已有 event/data 能力;首个非 message 事件 data=URI |
| 双模式 | HttpTransport 加 `Mode`(NEW/LEGACY)与可变 endpoint |
| SSE 流同步读 | legacy receiveLine 阻塞读流 |
| SRS FR-51 更新 | "旧 HTTP+SSE 兼容:探测 + 降级(2024-11-05)" |
| ADR-009 修订 | D3 决策收回:改为"实现旧协议兼容" |
