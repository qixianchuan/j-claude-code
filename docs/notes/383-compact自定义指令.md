# 383 - /compact 自定义指令(轮 R446)

> 阶段十一 G71。阶段十一计划文档 §2.2 记录的缺口:TUI 收了 `/compact` 的参数却丢弃。

## 1. 问题

压缩是"把早期对话换成一份摘要"。摘要是 LLM 生成的,而**摘要该侧重什么**其实取决于用户正在干什么:

- 正在对接接口 → "保留所有 API 契约细节"
- 正在收拾烂摊子 → "把未完成的 TODO 列全,别总结已完成的部分"
- 正在排查一个长尾 bug → "保留错误堆栈与失败命令原文"

没有这个入口时,用户只能祈祷摘要模板恰好保住了需要的东西——而模板是固定的六段结构
(Objective / Work State / …),它保证的是**格式一致**,不是**内容侧重**。

## 2. 实现

三段式透传,每段都很薄:

```
REPL/TUI: /compact <指示>
  → AgentLoop.fullCompactNow(String extraInstruction)
    → AutoCompactor.compact(..., String extraInstruction)
      → prompt = buildSummaryPrompt(...) + "\n\n用户本次压缩的额外要求(...):\n" + 指示
```

**两种重载都留着**(`compact/4` 与 `compact/5`、`fullCompactNow()` 与 `fullCompactNow(String)`):
既有调用点(自动压缩路径 `maybeCompact`)不关心指示,让它们继续调旧签名,
比给它们塞 `null` 更清楚地表达"这里本来就没有用户输入"。

## 3. 一个刻意的选择:追加,而不是替换模板

指示被拼在 prompt **末尾**,而不是替换掉 `SUMMARY_TEMPLATE`:

压缩产物接下来要当 system 前置段使用(notes/12 §2 D5),它必须仍然满足
"让另一个 agent 能接着干活"的结构要求。如果允许用户文本替换模板,
一句随手的"简短点"就可能产出无法作为 system 段使用的摘要——
**格式约束不能被一句自由文本破坏**。

所以措辞也写明了从属关系:"在不破坏上述摘要格式的前提下优先满足"。

## 4. TUI 的另一半修复

`Fullscreen` 此前是 `text.startsWith("/compact ")` 收下了参数、调用 `loop.fullCompactNow()` 时丢掉。
现在两端都把参数取出来传给同一个 5 参重载——与 notes/380 的拉平纪律一致:
**同一个命令在两个前端必须走同一条实现**,否则修了一边另一边还是旧的。

## 5. 验证

`AutoCompactorTest` +2(都是端到端,走真实 `compact` 流程):

- `compactCarriesExtraInstructionIntoSummaryPrompt`:断言**发给总结模型的 prompt**
  里含自定义指示;
- `compactWithoutInstructionKeepsPromptShape`(**反向断言**):不传指示时,
  prompt 里不得出现"额外要求"段——否则等于给所有既有用户默认改了行为。

为此给 `TestProvider` 加了一个 `lastSummaryRequest` 字段(此前只对总结调用计数、不留请求体)。
这是纯增量的测试替身改进,既有用例不受影响。
