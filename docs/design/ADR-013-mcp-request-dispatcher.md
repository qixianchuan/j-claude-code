# ADR-013 · MCP server→client request 分发器暂不实现(round 269)

## 状态
Accepted(2026-09-09)

## 背景
MCP 规范允许 server 向 client 发起 request(如 sampling/createMessage、roots/list),这类消息带 id,需要 client 响应。当前 jcc 的 `McpClient.drainPush`(notes/42 D1)对带 id 的推送只打警告:`[推送] server 请求未响应: <method>(未来支持,notes/42 D2)`——不响应。

## 决策
**暂不实现 request 分发器**(method 路由 + 异步回写)。理由(notes/152 D1):
1. 无真实 server 场景:本网络不可达公开 MCP server,`ANTHROPIC_API_KEY` 为空,无法验证 sampling/roots 等交互;
2. 分发器涉及并发语义(响应回写与轮询线程的交错),无场景压测的并发代码是负资产;
3. 警告已含 method 名(R269 测试钉住),server 侧能明确感知 client 能力边界。

## 影响
- 若未来接入真实 MCP server 且其发起 request:现有行为是警告+忽略,server 会超时,不会崩溃;
- 解除条件:出现真实需要 sampling/roots 的 server 场景,或 MCP 集成进入真机验证阶段。

## 回指
- notes/42 D1/D2(drainPush 消费)、notes/152 D1(评估)、notes/206(R269 学习)。
