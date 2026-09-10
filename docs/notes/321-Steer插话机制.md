# 321 - Steer 插话机制(soloncode-ref 精读)

> 轮 A 学习输入。参照:`soloncode-ref/soloncode-cli/.../portal/web/SteerInterceptor.java`
> 及 `event/payload/SteerPayload.java`、`WebController` 的 steer 端点。

## 1. 设计本质

用户在任务**运行中**插入的纠偏/补充消息,存进一个"邮箱队列"(transient,不落盘),
由拦截器在**下一个推理回合开始前**(消息组装的采样边界)排空并注入工作记忆。
关键性质:不打断进行中的模型流与工具调用;注入消息只进当前任务上下文。

## 2. 核心机制(照抄价值高的点)

1. **邮箱队列**:容量上限 5 条、单条 4096 字符;`offer` 进队,`drain` 排空
2. **注入时机 = onReasonStart**(每轮 turn 组装消息前),不是"随时塞进流"
3. **注入形态**:user 消息 + 前缀 `[用户实时补充] `,自带表意,不改 system prompt
4. **守卫 1|首轮不注入**:原始 prompt 必须先被采样,不篡改初始意图
5. **守卫 3|尾部 tool_calls 未闭合不注入**:避免 user 消息打断 tool_use/tool_result
   配对导致部分模型 400——等下一轮补齐结果后自然恢复
6. **无悬挂兜底|onAgentEnd 排空残留**:任务已结束仍未消费的插话广播 `steer_dropped`,
   前端转为普通排队消息重发——绝不允许"已接受但永不生效"(Codex issue #15842 教训)
7. **移除顺序**:先摘下邮箱再排空(remove 后到达的 offer 落进孤儿队列,由 offer 后复查兜住),
   防止 drain 与 remove 之间的竞态静默丢消息
8. **applied 信号必须发**:它是"注入已生效"的唯一确认,消费方据此清待生效态,防重复执行

## 3. 刻意取舍(不照抄的部分)

- **零持久化**:插话不写会话文件,不占窗口名额,任务结束即失效(Codex 双写且持久,它不做)
- Web 场景才需要 runId 防跨任务错投;CLI 场景单任务,可省

## 4. 落地到本项目(jclaudecode)

| SolonCode 概念 | 本项目对应 |
|---|---|
| AgentSession.attrs 邮箱 | `AgentLoop` 内的 `ConcurrentLinkedQueue<String>` 插话箱 |
| onReasonStart 注入 | `AgentLoop.runOnce` 组装请求前 drain 注入 |
| 守卫 1(首轮不注入) | 首轮本来就在组装原始 prompt,天然满足;守卫改为"本次 run 开始前排空即丢弃?不——转普通排队" |
| 守卫 3(tool_use 配对) | 本项目消息模型按"整轮 assistant 消息+成批 tool_result 回填",注入点天然在配对完成后,风险低;仍需断言测试锁定 |
| steer_dropped 兜底 | run 结束时若邮箱非空,残留插话转为下一条用户输入(打印提示) |
| 前缀标记 | `[用户实时补充] ` 同款前缀 |
| CLI 交互入口 | Fullscreen 运行中读键 → offer 进插话箱 |

## 5. 验收口径

- 长任务运行中输入文本 → 模型下一轮可见(带前缀)
- 任务结束后残留插话不丢:转为排队输入提示
- tool_use/tool_result 配对不被打断(守护测试)
