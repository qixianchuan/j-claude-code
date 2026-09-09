# 205 · 学习+迭代:resolveTools 会话级缓存(round 268)

> 学习轮(2026-09-09)
> 依据:plan R268 行 + notes/151 D2(收评估:收益小但真实存在)。

---

## 1. 学习事实(源码)

| 项 | 事实 |
|---|---|
| resolveTools 每轮重算 | AgentLoop L602:每轮 `tools.specs()`(LinkedHashMap 全量遍历+map toList)+ 过滤,54 工具时约 2 次流+1 次 stream 链 |
| 注册时机 | 内置 8 工具启动期(Cli L267-274);**MCP 工具运行期 connectMcp 时 register**(Cli L490/Fullscreen L729)→ 缓存必须带失效 |
| ToolRegistry | 无版本概念;javadoc 声明非线程安全、启动期登记、运行期注册需外部同步 |

## 2. 设计决策

| # | 决策 | 理由 |
|---|---|---|
| D1 | 失效用**注册表版本号**而非失效钩子 | AgentLoop 不感知 register 调用点;ToolRegistry.version() 在 register 时自增,resolveTools 比对版本不一致才重算——零侵入调用方,天然覆盖"MCP 注册后失效" |
| D2 | 缓存放 AgentLoop(resolveTools 结果)而非 ToolRegistry.specs() | specs() 调用方还有 ToolSearchTool;只缓存本消费点,行为面最小 |
| D3 | 阈值内分支(all.size()<=limit)同样缓存 | 返回的是同一 `all` 列表,缓存引用即可;版本号统一治理两个分支 |

## 3. 变更

| 文件 | 变更 |
|---|---|
| `ToolRegistry` | 加 `version` 字段(register 自增)+ `version()` 访问器 |
| `AgentLoop.resolveTools` | 缓存 `(cacheVersion, cacheResult)`:版本一致直接返回上次结果;不一致重算并更新 |

## 4. 验证计划

- AgentLoopResolveToolsTest 新增:缓存命中(两次调用同引用)、注册后失效(新工具出现在下一次结果)。
- 既有 belowThreshold/aboveThreshold 两例守护行为不变。
