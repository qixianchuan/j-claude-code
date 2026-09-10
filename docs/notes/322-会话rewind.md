# 322 - 会话 rewind(soloncode-ref SessionRewindService 精读)

> 轮 B 学习输入。参照:`soloncode-ref/soloncode-cli/.../session/SessionRewindService.java`

## 1. 参照实现的核心机制

1. **按锚点定位,不按前端条数**:前端能数的行与存储行不是一一对应(通知行/中断轮/合并气泡),
   以"首个匹配 runId 的消息"为稳定锚点,条数由服务端在真实列表上算
2. **宁可不删,不删错**:锚点未命中直接拒绝(anchorMissing),不退化成按条数删
3. **tool 链不可拆**:删除 ToolMessage 会连带回收同组 ToolMessage 及所属 Assistant(toolCalls);
   assistant(toolCalls) 与其 tool_result 若只删一边,部分模型直接 400
4. **先模拟再删除**:在副本上跑同一算法得出迭代次数与真实切点(effectiveAnchor),
   链式回溯可能越过请求锚点,以回溯后位置为准
5. **唯一删除入口**:内存缓存与文件必须经同一方法同步,绕过缓存直接截文件会把陈旧缓存写回
6. **降级路径**:老数据无 runId 时按条数删并标记 degraded,供 UI 提示

## 2. 落地到本项目的简化(刻意取舍)

| soloncode-ref | 本项目 | 原因 |
|---|---|---|
| 任意消息锚点(runId) | **锚点=用户输入轮**(含 Text 块的 user 消息) | CLI 场景没有前端 DOM 对齐问题;交互语义就是"撤销我最近 N 次输入及其全部产物" |
| tool 链模拟回溯 | **不需要**:切点天然在 user 轮头部 | 本项目消息序列是 user_text → assistant(tool_use) → user(tool_result) → … → assistant(终答);从 user_text 切,保留侧的 tool_use/result 配对天然完整 |
| 双层缓存同步 | 单层内存 + 全量原子重写 | Session.transcript 本就是全量重写模型(reset/compact 同款) |
| runId 元数据 | 无需 | 消息模型无 runId;user Text 块即锚 |

## 3. 设计

- `Session.rewindTurns(int turns)`:定位倒数第 `turns` 个"用户输入轮"(user 消息且含 Text 块,
  排除纯 tool_result 载体),从该处删除到结尾,重建转写并原子落盘;返回删除条数,无轮可删返回 0
- 保留侧不变量守护(测试):删除后不存在"assistant 含 tool_use 而下一 user 无对应 tool_result"
- TUI `/rewind [N]`(默认 1)+ REPL `/rewind [N]` 同口径;steer 注入消息也含 Text,同样计为一轮(语义正确:它也是一次用户输入)

## 4. 验收口径

- `/rewind` 删掉最近一轮问答(含其间全部工具调用与结果),resume 后状态一致
- `/rewind N` N 超过总轮数时回退到空会话(不报错)
- 纯 tool_result 消息绝不成为锚点
