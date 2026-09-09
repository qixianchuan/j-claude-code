# 263 · 学习:session 分段/压缩边界审计(R326,round 326)

> 学习轮(2026-09-09)
> 依据:计划 R326 行;方法:分段提示与压缩链路逐路径走查。

---

## 1. 压缩链路(结构清晰,无缺口)

```
prepareRequestMessages(AgentLoop L545):
  needsCompaction(原消息)? → 否:直发
    → 是:microcompact(免费视图,仅本次请求不落盘)→ 放得下?→ 用视图
      → 仍超:fullCompactNow()(LLM 摘要,失败内部跳过继续原消息)
```
- 三级降级(原样→微压缩视图→全量 LLM)每级失败都有出口(notes/11/12 设计);AutoCompactorTest 13 例 + MicroCompactorTest 5 例守护——✅ 无缺口。

## 2. 分段提示(JCC_SESSION_MAX_LINES)路径差异

| 路径 | 提示 | 判定 |
|---|---|---|
| REPL(Cli L558-562) | 每轮检查 messages+compactions > 500 → println 建议 /compact | ✅ |
| **TUI(Fullscreen)** | **无对应提示**——grep 零命中 | ⚠️ G49 |
| headless(-p 单次) | 天然短会话,无意义 | ✅ 不适用 |

- 影响:TUI 用户在长会话中拿不到"建议 /compact"提示,只能靠 tokenStatus 观感;但压缩本身在 TUI 可用(/compact 分支 L383)且 token 状态栏可见——缺口是**提示缺失**而非能力缺失。
- 修法(若做):TUI 轮首同款检查 → `state.notice = "(会话 N 条,建议 /compact)"`;风险:notice 是一次性通道,每轮覆盖用户其它提示——需选优先级策略。

## 3. 判定

- G49(TUI 分段提示缺失):**中优先**——用户可见性缺口,修法明确但涉及 notice 通道优先级设计(不是纯样板)→ R327 闭环,值得做(与纯记录项不同,这是 REPL/TUI 行为不齐)。
- 压缩链路:零缺口,R327 不动。
