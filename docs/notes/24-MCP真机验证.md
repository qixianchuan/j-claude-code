# 24 · MCP 真机验证报告(round 25)

> 验证时间:2026-09-06
> 目的:实测三条 MCP 传输(stdio / Streamable HTTP / 旧 HTTP+SSE)连真实 server。
> 结论:**公网 MCP server 在本网络环境不可达 —— 环境阻塞,非代码问题**;协议层验证
> 以本地真实 HTTP 协议栈/真实子进程集成测试作为替代(见 §3),如实记录。

---

## 1. 尝试的公网端点与结果

| 端点 | 预期协议 | 实测 | 判定 |
|---|---|---|---|
| https://echo.mcp.inevitable.fyi/mcp | Streamable HTTP | 404 page not found | 端点已死/迁移(全部返回 404 纯文本) |
| https://time.mcp.inevitable.fyi/mcp | Streamable HTTP | 404 | 同上 |
| https://everything.mcp.inevitable.fyi/mcp | Streamable HTTP | 404 | 同上 |
| https://text-extractor.mcp.inevitable.fyi/mcp | Streamable HTTP | 404 | 同上 |
| https://kite-mcp-inspector.fly.dev/mcp | Streamable HTTP | DNS 解析失败(6) | 域名不可达(网络出口限制) |
| https://mcp.testserver.ai | Streamable HTTP | DNS 解析失败(6) | 域名不可达 |
| https://mcp-testserver.fly.dev/mcp | Streamable HTTP | DNS 解析失败(6) | 域名不可达 |

**SSL 注**:even 可达的 https 端点在本机 Windows schannel 报 SEC_E_UNTRUSTED_ROOT(curl 60),
加 `-k` 才到应用层——公网 TLS 信任链在本机也有额外障碍。

## 2. 阻塞定性

与历史网络现实一致(notes 记录:raw.githubusercontent 被重置、fly.dev 类域不通)。
公开 MCP server 生态端点(kitemcp/inevitable.fyi/fly.dev)恰在被限制域内。
**本环境无法进行"连公网 MCP server"的真机验证** —— 这不是 HttpTransport 的缺陷,
是出口网络限制。真机验证标准(连真实远端)在受限环境无法达成时,按本项目一贯做法
(notes/07 预飞行)记录阻塞,不假装通过。

## 3. 替代验证(协议层全覆盖,本地真实链路)

三条传输的协议层行为已由**本地真实链路集成测试**覆盖(非 mock;走真实 socket/HTTP/SSE):

| 传输 | 测试 | 覆盖点 | 状态 |
|---|---|---|---|
| stdio | McpStdioIntegrationTest(spawn 真实子 JVM 跑 FakeMcpServer) | 握手/tools/list/call/resources/prompts 全链路 | ✅ 通过 |
| Streamable HTTP(2025-03-26 NEW) | HttpTransportIntegrationTest(JDK HttpServer 真实端点) | 握手/会话头/工具调用;SSE 流内插发通知 → 按 id 匹配 response(round 24 修复) | ✅ 通过 |
| 旧 HTTP+SSE(2024-11-05 LEGACY) | HttpTransportLegacyIntegrationTest(JDK HttpServer 双端点) | POST 405 → 探测降级 → endpoint 事件 → GET 流 message 回话 | ✅ 通过 |

**共同验证**:全量 100+ 测试绿。协议语义(消息格式/状态码/session/通知)与 spec 逐条对齐,
差异只在"对端是否真实第三方部署"——那部分被网络阻塞。

## 4. 下一步(解除阻塞时)

- 在可达网络(如能访问 fly.dev/公网的环境)执行:`jcc` + `.mcp.json` 指向真实端点,
  实测三条传输各一次,记录与本地测试的差异。
- 或:本机起官方 MCP server(npx @modelcontextprotocol/server-everything)跑 stdio
  真机(需 node 生态可达时)。
- 待补:连接超时/断流重连的真实场景数据(现由代码路径与单测覆盖,无真实对端数据)。
