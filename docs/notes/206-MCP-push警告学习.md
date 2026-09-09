# 206 · 学习:MCP push 警告已含 method 名(round 269)

> 学习轮(2026-09-09)
> 依据:plan R269 行("drainPush 警告文案补 method 名")+ notes/152 D1。

---

## 1. 学习发现:plan 预估的"一行改动"已实现

精读 `McpClient.drainPush`(L249-268)证实:

| 分支 | 现状文案 | plan 预估 |
|---|---|---|
| server request(带 id) | `[推送] server 请求未响应: <method>(未来支持,notes/42 D2)` —— **已含 method 名**,缺省 "unknown" | "警告补 method 名" |
| notification(无 id) | `[推送] <method>: <params>` —— 已含 | 未提及 |

结论:**无需代码改动**(第五波同类情形,notes/194/196 先例)。

## 2. 本轮实际交付

| # | 动作 | 理由 |
|---|---|---|
| D1 | **ADR-013**:request 分发器"暂不实现"决策入档,记录解除条件 | plan R269 要求"分发器设计先行,实现留待真实 server 场景";设计结论即"不做",理由与解除条件须可追溯 |
| D2 | `McpPushConsumeTest` 补 stderr 断言:警告含 method 名 | 现有 drainPushConsumesBeforeRpc 只断言队列清空,文案无守护;钉住防止未来回退成不含 method 的笼统警告 |

## 3. 验证

- 新测试 `drainPushWarningIncludesMethodName`:FakeTransport 推入带 id 的 request,捕获 System.err,断言含 `tools/call` 与 "未响应"。
- 全量 mvn test 绿(409→410)。
