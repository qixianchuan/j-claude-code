# 386 - Anthropic thinking 预算(轮 R449)

> 阶段十一 G75。缺口证据见 notes/378 §2:`/effort` 此前只接 OpenAI 方言,
> 对 Anthropic 明说"暂不生效"。

## 1. 补完 `/effort` 的另一半

阶段十做 G62 时,`/effort` 只覆盖 OpenAI 的 `reasoning_effort`,Anthropic 侧留了候选池。
本轮补齐:同一个 `/effort` 命令,按 provider 分方言落地。

```
/effort high
  ├─ OpenAI 侧  → reasoning_effort: "high"          (已有)
  └─ Anthropic → thinking: {type: enabled, budget_tokens: 32768}   (本轮)
```

强度 → 预算的映射(`ModelDialect.ANTHROPIC_THINKING_BUDGETS`):

| 强度 | budget_tokens |
|---|---|
| minimal | 1024 |
| low | 4096 |
| medium | 16384 |
| high | 32768 |

## 2. 一个**必须**处理的协议约束

官方要求 `budget_tokens < max_tokens`。若用户设了 `high`(32768)而本次请求
`max_tokens` 是 4096,直接发出去会 400。

处置:**抬高 `max_tokens` 到 `budget + 2048`**,而不是静默不发 thinking——
后者会变成又一处"设了但没生效"的静默降级,正是阶段十一要消灭的那类问题。
测试 `anthropicSendsThinkingBudgetWhenEffortSet` 断言 `max_tokens > budget_tokens`。

## 3. 能力判断:承认它是启发式

本仓不联网拉模型元数据,只能按命名约定判断谁支持扩展思考:
Claude 3.7/4 系支持,更早的 3-5/3-0 与 instant 不支持。

**判断可能过时或误判**,所以留了环境变量逃生口:

| 变量 | 作用 |
|---|---|
| `JCC_ANTHROPIC_THINKING=1` | 强制启用(以用户判断为准) |
| `JCC_ANTHROPIC_THINKING=0` | 强制关闭 |

这条"我可能判断错,所以给你开关"的写法,与阶段十一的整体口径一致:
**宁可暴露不确定性,也不要静默替用户决定。**

## 4. `/effort` 的文案按方言回答

新增 `Cli.modelSupportsEffort(model)`:Anthropic 侧看扩展思考支持性、
OpenAI 侧看 `reasoning_effort` 支持性;两端共用 `/effort`,但"是否生效"由方言决定。

`effortDialectNote(model)` 给出落地说明:
- Anthropic: `Anthropic thinking 预算 32768 tok`(或"当前模型按命名判断不支持扩展思考
  (JCC_ANTHROPIC_THINKING=1 可强制)")
- OpenAI: `OpenAI reasoning_effort`

设置成功后文案变成"(Anthropic thinking 预算 32768 tok,对模型 claude-sonnet-4-6 生效)";
不支持时明说"该设置暂不生效"而不是假装成功。

## 5. 反向断言

`anthropicOmitsThinkingWithoutEffort`:**没配强度就完全不发 `thinking`**,
且 `max_tokens` 保持请求原值——否则等于给所有既有用户默认改了请求体。
这与阶段十一 G53(提示词缓存默认关)同款纪律:**新能力默认不改变既有请求形态。**

## 6. 验证

`ImageAndThinkingTest` 的 thinking 三例:

- 设了 `high` + claude 模型 → `thinking.type=enabled`、`budget_tokens=32768`、
  `max_tokens > budget`(协议约束)
- 未设强度 → `thinking` 字段缺失、`max_tokens` 等于请求值(反向断言)
- 能力判断:`gpt-4o-mini` / `claude-3-5-sonnet` 为 false、`claude-sonnet-4-6` 为 true

测试用包内本地 HttpServer 捕获真实请求体断言,并共享 `@AfterEach` 复位会话强度
(`ModelDialect.sessionEffort` 是进程级可变状态,不复位会污染其它用例)。
