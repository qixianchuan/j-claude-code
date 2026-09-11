# 376 - /effort 会话内调推理强度(轮 R439,阶段十 G62)

> 学自 Codex 的 reasoning effort 档位(/model 联动)。此前本仓只有
> `JCC_REASONING_EFFORT` 环境变量,启动定死,会话内不可调。

## 1. 落地面

| 组件 | 职责 |
|---|---|
| `ModelDialect` | +`setSessionEffort`/`sessionEffort`(volatile 静态持有,与 UsageTracker.shared 同先例);`reasoningEffort()` 优先级:**会话覆盖 → 环境变量**,取值非法一律不发送 |
| REPL/TUI `/effort` | 无参=查看当前口径(会话覆盖/环境变量/未设置 + 模型是否支持);`off`=清除覆盖;级别=设置(大小写归一) |
| `Cli.effortLine`(public 静态) | 纯逻辑抽出,支持性判定经函数式参数注入——REPL/TUI 同一实现,直测不依赖真实模型名 |

## 2. 刻意取舍

- **只接 OpenAI reasoning_effort**:Anthropic 的 thinking 预算(budget_tokens)是另一套
  参数语义,且本仓 Anthropic 侧尚未接 thinking 开关——一起做会夹带协议改动,入候选池
- **不支持模型的设置可执行但明确"暂不生效"**:用户先调好档位再 /model 切到 o 系,
  比报错拒绝更顺手;文案必须诚实说"暂不生效"
- **会话级不持久**:要持久用环境变量——/effort 与 /model 同为会话调节,/model 也不持久
- **静态可变状态的边界**:与 UsageTracker.shared 同一先例(对当前 provider 的会话级调节);
  测试 @AfterEach 强制复位,防静态状态污染

## 3. 验收

- EffortSessionTest 6 例:覆盖优先于环境变量/清除回落/非法值拒绝且不留半生效状态/
  大小写归一/effortLine 设置-查看-清除流程/非法参数与不支持模型的诚实文案
