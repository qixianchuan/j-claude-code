# 42 MCP 推送消费学习(round 41 计划)

学习记录(2026-09-07)
目的:round 34 GET 下行流填充的 pushQueue 现在可以被 McpClient 消费——server 主动 requests/notifications 不再丢弃。

## 1. 现状审计

| 组件 | 现状 |
|---|---|
| HttpTransport.pollPush() | 非阻塞取队列头(JSON-RPC 文本);队列空→null(MCP GET 流守护线程持续填充) |
| McpClient.callTool() | 调 rpc.call("tools/call", params);完全不关心 pushQueue |
| McpClient.readResource()/getPrompt() | 同上,只关心同步 response |
| JsonRpcClient.call() | send+receiveLine 成对;receiveLine 只读 POST 响应,不读推送队列 |

**核心问题**:GET 下行流(round 34)把 server 主动推送塞进队列,但没有消费方——server 发的 requests 永远等不到响应,notifications 永远不被日志。callTool 等同步 RPC 完全不感知推送。

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | call() 前轮询 | 每次 McpClient 调 rpc.call() 前,先 pollPush() 清空队列:notification→日志;request→记录警告(无响应) |
| D2 | 不做异步推送处理 | server requests 的正确响应需业务逻辑,本轮只做"看到并记录",响应留未来 |
| D3 | 通知日志 | notification→System.err.println("[推送] " + data);request→"[推送] server 请求未响应(未来支持)" |
| D4 | 轮询位置 | 放在 McpClient 的 callTool/readResource/getPrompt 开头(所有同步 RPC 入口);或抽一个 drainPush() 方法统一调 |
| D5 | 测试 | 假 transport 返回推送队列内容;验证 callTool 前消费;通知被日志(request 被警告) |
