# 23 · MCP GET 长连推送流学习

> 学习记录(2026-09-06)
> 目的:HttpTransport(NEW 模式)补 GET 长连——接收 server 主动 requests/notifications。
> 此前 ADR-009/notes/20 划"需要时再加"(消费 tools 的同步 POST 往返已够)。
> 输入来源:MCP spec 2025-06-18 transports(Streamable HTTP §listening)精读。

---

## 1. spec 明文(GET 流语义)

| 规则 | 内容 |
|---|---|
| 客户端 MAY | GET MCP endpoint(`Accept: text/event-stream`)开 SSE 流 |
| server 二选一 | 返回 SSE 流;或 **405**(不提供该能力)—— 客户端必须容忍 |
| 流上内容 | server MAY 发 JSON-RPC **requests / notifications**(应与并发 client 请求无关) |
| 禁止 | server **不得**在流上发 JSON-RPC response,除非是 resume 关联此前 client 请求 |
| 任一方可关流 | server/client MAY 随时关闭 |
| 多连接 | client MAY 保持多个流;server 每条消息只在**一条**流发,不得广播 |
| resume(可选) | server MAY 给 SSE 事件带 `id`(会话内唯一);client 断线重连 GET 带 `Last-Event-ID` → server 回放 |
| 会话 | 流也受 Mcp-Session-Id 约束(握手后同会话) |

**关键洞察**:GET 流 = server→client 的**下行通道**;上行仍是 POST。
对我们:流上可能出现的主动消息两类:
- **requests**(server 要 client 做事,如采样请求)——我们不做 sampling(官方 MAY),遇请求可回 error 或忽略
- **notifications**(如 resources updated / logs)——我们未订阅 listChanged/订阅,实际会收到什么取决于 server

## 2. 现有 HttpTransport(NEW 模式)缺口

现状(receiveLine):
- POST 响应若是 SSE 流 → readSseResponse **取首帧即返回**(轮询式:一请求一响应)
- **无持续 GET 流**;server 主动推送收不到
- 若 server 在 POST 的 SSE 流上先发 notifications 再发 response,当前实现取首帧 → **可能把 notification 当 response 返回**(JsonRpcClient 会因 id 不匹配跳过 → 死循环读到 response 为止?—— 不:readSseResponse 只返回首帧,上层 JsonRpcClient 拿首帧 notification(无 id)继续等 receiveLine → 但 POST 流已被读完关闭 → 下个 receiveLine 无 pendingBody → 抛错!)

**结论:当前实现隐含假设 "POST 响应流 = 恰好一个 response 帧"**。对纯 request/response server 成立;对会在响应流里插通知的 server 是 bug 源。

## 3. 设计:补 GET 长连(范围克制)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 独立 GET 流 | NEW 模式下握手后选做:GET 开下行流;收到 requests/notifications 入**推送队列**(不阻塞 POST 往返) |
| D2 | 消费模型 | 队列由 receiveLine 的"等待循环"顺带消费:JsonRpcClient.call 循环 receiveLine 时,若拿到的是推送通知(无 id 或 id 不匹配)已有跳过逻辑——**把下行流并入同一读取源即可零改动复用** |
| D3 | 融合读取 | 简化方案:GET 流与 POST 响应流**共用一个下行事件流抽象**:所有"从 server 收"统一走下行流;POST 只负责上行。response 也经下行流到达?—— **不行**:spec 说 response 在 POST 的 SSE 流上(除非 resume),GET 流不传 response。两种流并存语义不同 |
| D4 | 务实方案 | ① POST 响应流:完整读完,收集其中**首个 response**(id 匹配),其余 notification/request 丢日志(不崩);② 另开 GET 下行流,推送进队列;③ receiveLine 在无 pending POST 时读下行流队列(供未来用,先只做 ①②,③记录为开放项) |
| D5 | 405 容忍 | GET 得 405 → 无下行流,静默降级(纯请求/响应模式,现状) |
| D6 | resume/Last-Event-ID | 不做(断线重连按新会话;官方 MAY 项) |

**范围收敛**:本轮**修 D4-① 的 bug**(POST SSE 流内插通知时,正确取出 response 而非首帧),GET 下行流(②)作为可选增强 —— 若实现成本高则记录开放项。

## 4. 落地映射

| 学到 | 落地 |
|---|---|
| POST 流内可插通知 | readSseResponse → 改为"读完整流,返回 id 匹配当前请求的 response;无则抛错";通知/无关消息跳过(日志) |
| 流关闭时机 | server 发完 response SHOULD 关流;HttpClient 读完整流自然结束 |
| 405 容忍 | GET 流选做时的降级路径 |
| SRS FR-51 | 更新:POST 流内通知容忍 + (可选)GET 下行流 |
| ADR-009 | 修订:补充"POST SSE 流多帧处理"决策 |
