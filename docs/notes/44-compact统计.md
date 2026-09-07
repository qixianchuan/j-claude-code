# 44 · /compact 压缩统计学习(round 43 计划)

> 学习记录(2026-09-07)
> 目的:压缩成功后输出压缩前后 token 统计,用户能直观看到压缩效果。
> 输入:AgentLoop.fullCompactNow()(L512-520)+ TokenEstimator 源码审计。

---

## 1. 现状审计

| 组件 | 现状 | 缺口 |
|---|---|---|
| fullCompactNow() | 调 AutoCompactor.compact → observer.onCompaction(summary, preserved) → 返回 summary 文本 | 返回的是摘要文本,不含"压缩前后 token 数"统计;Cli 只打印 summary,看不到压缩收益 |
| TokenEstimator.estimate(messages) | 按码点分类估算一组消息的 token 数(round 32) | 有估算能力,但 fullCompactNow 未使用 |
| TokenEstimator.status(messages, limit) | 返回 NORMAL/APPROACHING/OVER_LIMIT 状态 | 只给分级,不给具体数字 |
| observer.onCompaction | 回调收到摘要 + 保留消息 | 回调签名不含前后 token 统计 |

**核心问题**:`/compact` 之后用户只看到一段摘要文本,不知道"原来多少 token、现在多少 token、省了多少"。这对判断压缩是否值得是有用的反馈(尤其大会话)。

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 统计位置 | fullCompactNow() 内压缩前 estimate(全量消息)、压缩后 estimate(保留消息)→ 两数都返回 |
| D2 | 返回形态 | 新增 record `CompactStats(int beforeTokens, int afterTokens, int savedPct)`,fullCompactNow 返回它(替换 String 返回,签名变化——调用方只有 Cli /compact 与自动压缩两处,audit 确认) |
| D3 | 输出文案 | Cli 收到 stats 后打印:`[已压缩] 1234 → 567 token(-54%);详情: <summary 首行>` |
| D4 | 自动压缩路径 | 自动压缩(round 32 触发)也走同一统计,但输出保持原有级别(仅 statusText),不打扰;统计只在 /compact 手动路径打印 |
| D5 | 测试 | 构造短/长会话:压缩前 > 压缩后;savedPct 计算正确;null(无需压缩)路径不崩 |
