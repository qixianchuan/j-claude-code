# ADR-004:上下文与压缩策略(Context & Compaction)

> 状态:已接受(compaction v0.2 已实现,2026-09-06 round 9)
> 关联需求:SRS FR-07 / FR-07b(P1)、FR-04;决策 3 的"v0.2 压缩预案"已按 notes/12 执行完毕
> 依据:notes/02 §B(五层)/§C(token budget)、notes/03(opencode 对照,含 V2 关键常量)

## 背景

压缩是 Claude Code 能干长活的真正原因,但 v0.1 的验收(A1~A6)不依赖它;
SRS 已把完整压缩放 v0.2。v0.1 只做:**token 估算 + 接近上限的可见提示**,
同时把压缩的**集成点与决策预案**写死,避免 v0.2 动 loop 结构。

## 决策

1. **v0.1 范围**:`estimateTokens(messages)` 粗估 + 每轮结束时检查:
   - 阈值:输入估算 > `contextLimit - safetyBuffer` 时输出醒目提示
     ("上下文已使用 ~X%,建议 /compact 或开新会话",FR-07 上半);
   - 常量参照(notes/03):safetyBuffer 默认 20_000;估算用 4/3 padding 系数(notes/02 §B);
   - 不实现任何压缩动作。
2. **预留接口(给 v0.2)**:loop 内压缩触发点做成单点:
   `ContextManager.onTurnFinished(...) → Optional<CompactionAction>`,v0.1 该实现只返回"警告",
   v0.2 在此挂"压缩"动作而 loop 主流程不变。
3. **v0.2 压缩预案(记录在案,届时按此实现并对照笔记复核)**:
   - 触发:超 `context - buffer`(buffer 可配,默认 20k,notes/03 V2);
   - 选段 `select`:`recent` 保留原样 ≤ 预算(参照 keep.tokens 默认 8k;可配);`head` 送总结;
   - 总结调用:**不给工具**(tools=[])、maxTokens ≤ 4096、失败**跳过不崩**(notes/03 §1);
   - 摘要模板 = "交接文档":Objective / Important Details / Work State(Completed/Active/Blocked)/
     Next Move / Relevant Files;保留精确路径/符号/命令/错误串;不提压缩过程(notes/03);
   - 有旧摘要 → 合并更新(prior + conversation,冲突以 conversation 为准);
   - 压缩点作为**会话结构的一部分**落 JSONL(compaction 标记消息,ADR-001 中立模型加一类
     `CompactionSummary` 内容块或 meta 行),支撑 resume/fork(notes/03 §3);
   - 不做服务端 cache_edits / 不做 prune 微压缩首版(它们是优化,notes/03 §4)。
4. **token 估算 v0.1 实现**:对中立消息 JSON 序列化后按 `字符数 * 4/3 / 4` 估算近似 token
   (中文按此偏保守,提示文案说明"近似");精确计数留给 v0.2(需要时不引入第三方 tokenizer)。

## 备选与理由
- v0.1 就实现全量总结压缩:挤占工具/权限/loop 的验证时间,A1 不依赖它 → 推迟(v0.2)。
- 引第三方 tokenizer(如 tiktoken):NFR-7 依赖最小;近似值足够触发提示 → 不引。

## 后果
- loop 结构在 v0.1 定稿时不包含压缩分支,但保留 `ContextManager` 缝,后续低成本插入。
- 估算不准只会"提前/滞后提示",不会丢数据;文案注明近似,避免误导。


> **2026-09-06 round 9 更新**:决策 3 的 v0.2 预案已全部落地 ——
> 触发(estimate > context - buffer,每轮请求前)、选段(尾部贪心 keep.tokens=8000,不拆工具对)、
> 总结(tools=[]、maxTokens 4096、失败跳过)、摘要模板(五段式中文交接文档)、旧摘要合并、
> JSONL 压缩点(`{"type":"compaction",...}`)与 resume 恢复、摘要前置 system prompt、`/compact` 手动触发。
> 实现对照:notes/12;原始预案与落地差异不改变决策方向,仅常量命名与序列化细节按 notes/12 修正。
## 开放问题
- contextLimit 数值:按 provider/model 元数据表提供(Anthropic 200k 档、OpenAI 128k 档…),
  v0.1 内置一张模型→上下文上限的映射表(可被 env 覆盖),实现时补全常用模型。

> **2026-09-07 round 32 更新(notes/34)**:token 估算策略修订。
> 决策:
> 1. **按码点分类估算**(notes/34 D1):遍历消息 JSON 字符串的 codePoint 分类计数——
>    ASCII(0x00~0x7F)按 4 字符/token;CJK(0x4E00~0x9FFF 等表意区)按 ~1.2 字符/token;
>    其余(emoji/符号)按 ~2 字符/token。替代旧的"统一 4 字符/token"(中文低估 3~6 倍,
>    导致压缩触发偏晚、可能溢出上下文)。
> 2. **usageRatio 去夹断**(notes/34 D2):去掉 `Math.min(1.0, ratio)`,超限返回真实比例(>1.0),
>    `status` 判定顺序改为先判 `>1.0`(OVER_LIMIT)再判 0.8/0.6;显示层百分比仍夹 100(仅视觉)。
> 3. **不引 tokenizer 库**(notes/34 D4,NFR-7):码点分类足够把误差压到 ±30% 内;
>    精确计数留 `count_tokens` API 升级路径(opencode 用 `@anthropic-ai/tokenizer`,本项目不引)。
> 4. 触发阈值不变(AutoCompactor 仍用 `contextLimit - buffer`);估算变准后中文会话
>    能按时触发压缩,英文会话不受影响(notes/34 D3)。
