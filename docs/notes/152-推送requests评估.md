# 152 · MCP 推送消费 requests 处理评估(round 192)

> 学习评估(2026-09-09)
> 目的:评估 drainPush 对 server 主动 requests(带 id 的推送)的处理现状与是否落地响应。
> 依据:McpClient.drainPush(L245-255,notes/42)+ Transport.pollPush。

---

## 1. 现状审计

| 维度 | 现状 |
|---|---|
| notification(无 id) | → 日志(已消费) |
| request(带 id) | → **警告**"未来支持响应"(notes/42 留待) |
| 调用点 | callTool/readResource/getPrompt 前置 drainPush;轮询非阻塞 |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 暂不落地响应 | 响应 server requests 需要 request 分发器(按 method 路由到 handler)+ 异步回写响应;当前无真实 server 场景(真机 MCP 不可达),先评估不实现 |
| D2 | 最小增强(可选) | 警告文案补 method 名,便于排障(一行改动);收益小,并入未来 |
| D3 | 现状判定 | 警告即安全兜底:不响应不会挂起(HTTP 传输 request 无回话亦可);记入路线图"MCP 推送消费(server 主动 requests 处理)" |

## 3. 验证

评估轮无代码变更;现有 McpPushConsumeTest 已覆盖 notification→日志 / request→警告两分支。
