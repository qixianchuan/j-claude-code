# 342 - P2 候选池筛选:UiState 双锁 CME 修复(轮16)

> 阶段四轮 1。纪律(notes/340):每条候选先核实现状,再决定修或降级。

## 1. 筛选结论(3 条候选)

| 候选 | 核查结果 | 处置 |
|---|---|---|
| UiState 双锁 CME | **实锤**:addToolEvent 锁 `toolEvents` 实例、渲染(Fullscreen 257 `synchronized(state)` → Layout.compose 遍历 toolEvents)锁 `state` 实例,两锁无互斥;并发压测稳定复现 ConcurrentModificationException | **已修**:锁统一到 `this`(UiState 实例),与渲染临界区同一把锁;压测转为回归(UiStateConcurrencyTest,5 万轮渲染 × worker 高频插入) |
| 协议版本头 | 已有:HttpTransport 握手后携带 `MCP-Protocol-Version`(setSession);Anthropic 恒带 anthropic-version | 非缺口,不修 |
| OAuth state 排序 | 不适用:OAuthCallbackServer 只收 code 无 state 校验,OAuthFlow 授权 URL 也未发 state(靠 PKCE 防注入) | 降级:state 全链路缺失,单独记录为将来加 CSRF 防护时的整体工作,无"排序"可修 |

## 2. 修复要点

- `synchronized (toolEvents)` → `synchronized (this)`:与 Fullscreen 渲染的
  `synchronized(state)` 同一对象,worker 插入与渲染遍历恢复互斥
- 类注释"已知隐患(未修)"段改写为"锁约定(已修)",注明复现手段与回归测试名
- 复现优先:先写压测在未修复代码上取证(0.06s 内稳定 CME),再修——修复有效性有对照

## 3. 验证

- UiStateConcurrencyTest:修复前 1 败(CME),修复后稳定绿
- 全量 mvn test:BUILD SUCCESS(零回归)

## 4. 教训

"两把锁锁同一份数据的不同部分"是最容易漏的并发坑——单看 addToolEvent 是线程安全的
(锁了),单看渲染遍历也是线程安全的(锁了),合起来才出 CME。类注释里挂"已知隐患"
是对的(如实记录),但配了复现压测后才真正闭环。
