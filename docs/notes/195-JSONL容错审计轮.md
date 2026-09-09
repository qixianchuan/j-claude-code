# 195 · 迭代:JSONL 容错审计轮——无功能变更,断言目标整理(round 254)

> 迭代轮(2026-09-09)
> 依据:notes/194(D1:容错已实现且与官方一致,本轮无功能变更;D2:G-b 警告流不强断言)。

---

## 1. 决策记录

| # | 决策 | 内容 |
|---|---|---|
| D1 | 无代码变更 | Session.resume 的坏行跳过+警告(notes/52)、空行跳过、未识别行保留均已实现(L180-184/L153-156/L176-179),重构反而引入回归风险 |
| D2 | 实现动作并入 R255 | G-a(混合好/坏行恢复)、G-c(坏行不进 messages 但进 transcript)两条断言目标在 R255 验证轮以测试兑现 |
| D3 | G-b 降级 | System.err 为静态调用,注入需改 resume 签名;按 YAGNI 不为断言警告文本重构,只断言"恢复成功+消息数正确" |

## 2. R255 断言目标(交接)

1. 写入 3 行:好消息 + 坏 JSON + 未识别 type 行 → resume 成功,messages 恰 1 条,transcript 含坏行与未识别行原文。
2. 全坏文件 → resume 返回空消息会话,不抛异常(与 mcp.json 的 brokenFileYieldsEmptyWithWarning 同语义)。
3. 消息级部分损坏(content 非数组/未知块)→ 块丢弃但消息保留(parseMessage 既有语义)。
