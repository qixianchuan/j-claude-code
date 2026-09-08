# 142 · /compact beforeSummary 内容断言(round 175)

> 测试补充(2026-09-08)
> 目的:/compact 前摘要(beforeSummary)补内容级断言,不止非空。
> 输入:AgentLoopTest.fullCompactNowReturnsTokenStats(L112-126)+AgentLoop.java L546 审计。

---

## 1. 现状审计

| 字段 | 现状 |
|---|---|
| stats.summary() | `assertTrue(summary().contains("Objective"))`(L126) |
| stats.beforeSummary() | 仅 `assertNotNull`(R151/notes/127) |
| 实现 | `beforeSummary = preview(session.systemSummary())`(AgentLoop L546) |

## 2. 首跑失败修正

| # | 决策 | 内容 |
|---|---|---|
| D1 | 初版断言 | `beforeSummary().contains("Objective")` — **首跑失败** |
| D2 | 根因 | beforeSummary 是**上一次**压缩摘要的预览(notes/80 D2);测试中首次压缩无历史 → **空串** |
| D3 | 修正断言 | `assertEquals("", stats.beforeSummary())` — 钉住"首次压缩无前置摘要→空串"行为 |

## 3. 教训

beforeSummary 语义是"压缩前的旧摘要",首次压缩必为空;断言前须先确认字段语义(同 R171 G4 教训)。
