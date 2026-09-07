# 35 · MCP GET 下行长连实现设计(round 34 计划)

> 学习记录(2026-09-07)
> 目的:notes/23 开放项 D4-② —— NEW 模式补 GET 下行流,接收 server 主动 requests/notifications。
> 输入:HttpTransport.java 现状审计(631 行)+ notes/23 设计(D1~D6)。

---

## 1. 现状审计(HttpTransport,round 24 后)

| 现状 | 说明 |
|---|---|
| NEW 模式往返 | `receiveLine` → `doPost`(POST 到 postEndpoint)→ `handleResponse` → JSON 直接返回 / SSE 走 `readSseForResponse`(读完整流按 id 匹配,round 24 已修 D4-①) |
| 无 GET 下行流 | server 主动 requests/notifications 收不到(除非插在 POST 响应流里,已容忍) |
| 202 占位 | POST 202(无回话)返回占位串 `"202"`,上层无消息可等 |
| LEGACY 模式 | 已有 GET SSE 流(`legacyIn` + `legacyParser`),靠 `readLegacyEvent` 读 endpoint 事件与回话 |
| 线程模型 | 全部 `synchronized` 串行;无后台线程(除 LEGACY 读超时守护池) |

**关键洞察**:LEGACY 的 `legacyIn`/`readLegacyEvent` 就是现成的"下行流 + 事件读取"范例,与 spec 的 GET 流语义一致——NEW 模式可复用同款模式(新开 GET 流 + 队列)。

## 2. spec 口径回顾(notes/23 §1)

| 条款 | 语义 |
|---|---|
| client MAY | GET MCP endpoint(`Accept: text/event-stream`)开 SSE 流 = 下行通道 |
| 下行事件 | server→client 的 requests(id)/notifications(无 id);response 仍走 POST 流 |
| 405 容忍 | GET 被 405 拒 → 无下行流,纯请求/响应模式(现状),静默降级 |
| resume(可选) | `Last-Event-ID` 回放;官方 MAY,不做(notes/23 D6) |

## 3. 设计决策(对齐 notes/23 D4-②,收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 独立 GET 下行流 | NEW 模式 initialize 握手成功后(可选,默认开)另开 GET 流(`Accept: text/event-stream`);GET 收到 SSE 帧(requests/notifications)解析后入**推送队列** |
| D2 | 队列消费模型 | `receiveLine` 的等待循环顺带消费:无 pending POST 时优先从推送队列取一条(供上层处理 server 主动请求);队列空则阻塞等 GET 流下一帧(未来);本轮只做"入队 + 可查询",阻塞等待记录开放项 |
| D3 | 不干扰 POST 往返 | GET 流是**独立连接**:POST 响应流语义不变(读完整流按 id 匹配);下行流只补"主动推送"能力 |
| D4 | 405 静默降级 | GET 得 405/404 → 关闭该流,回到纯 POST 模式(现状),不报错不改变上层行为 |
| D5 | 可配开关 | env `JCC_MCP_GET_STREAM=0` 关;默认开(0/1 双态,与 JCC_TUI/JCC_ANSI 风格一致) |
| D6 | 不做 | `Last-Event-ID` 重放(断线按新会话)、下行 response 处理(GET 流不传 response)、后台线程阻塞等待(避免线程泄漏,队列空时 receiveLine 无 pending 即返回"暂无推送"占位) |

**范围克制**:本轮核心 = "GET 下行流建立 + 推送入队 + 405 降级 + 开关",不做阻塞式轮询线程。
上游 McpClient 暂不消费推送(server 主动请求按协议可回,但属新功能,记录开放项)。

## 4. 落地映射

| 学到 | 落地 |
|---|---|
| LEGACY 下行流范例 | NEW 模式新增 `getStream`(BufferedReader+SseFrameParser)+ `pushQueue`(ArrayDeque<String>) |
| 405 容忍 | GET 非 2xx → 关流置 null,降级纯 POST |
| 开关 | `JCC_MCP_GET_STREAM` env;默认开 |
| SRS FR-51 | 补"GET 下行流(可选,405 降级)" |
| ADR-009 | 修订:补"GET 下行流"决策 |
