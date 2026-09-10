# 333 - 无头模式协议与 --continue(soloncode-ref 精读)

> 阶段三 轮1 学习输入。参照:`soloncode-ref/soloncode-cli/docs/run-headless-mode.md`(529 行,
> 面向 CI/CD 的非交互执行入口规范)、`PrintMode.java:84`、`command/builtin/ContinueCommand.java`。

## 1. 参照设计的本质

1. **三格式输出**:`text`(纯文本)/ `json`(单个结果对象)/ `stream-json`(逐行 JSONL 事件流)。
   事件形态**对齐 Claude Code**:`system/init` → `assistant`(text 与 tool_use)→ `user`(tool_result)
   → `result` / `error`
2. **退出码是契约的一部分**:0 成功 / 1 运行出错 / 2 超最大轮次 / 3 未给提示词 / 4 超预算。
   CI 靠退出码决定中断还是告警——**不是靠解析输出文本**
3. **`--continue` 是"自动解析最近会话 id 的 --resume"**:`ContinueCommand` 还支持
   `/continue <sessionId>` 做 IM 跨会话控制,但 CLI 侧的核心价值就是"不用手工复制会话 id"
4. **事件里带 metrics**:result 事件含 `total_tokens/prompt_tokens/completion_tokens/duration_ms`
   与 `total_cost_usd`——可观测性从第一天就长在协议里

## 2. 落地到本项目(轮1)

| SolonCode 概念 | 本项目对应 |
|---|---|
| `--output-format text\|json\|stream-json` | 同名词旗标;**默认 json**(与改造前逐字一致,不破既有 CI) |
| `system/init` 事件 | `HeadlessOutput.init()`,带 session_id/model/version/tools |
| assistant text 增量 | `HeadlessOutput.text(delta)` 作为 `runOnce` 的 delta 消费者 |
| tool_use / tool_result 事件 | `HeadlessOutput` **同时实现 ToolObserver**,两条回调汇进同一条输出通道 |
| `--continue` | `Cli.parseArgs` 加旗标 → `run()` 用 `Session.listSessions(cwd).get(0)` 解析最近会话 → 复用既有 resume 链路 |
| 退出码 0/1/2 | 沿用既有(0 成功 / 1 运行错误 / 2 max_turns);3(未给提示词)与 4(超预算)留待 G15 预算轮 |

## 3. 刻意取舍(不照抄的部分)

- **不引入 `--verbose` 开关**:soloncode 规定"stream-json 必须配 --verbose 才真的流",
  本仓没有 verbose 概念,再叠一层静默降级只会让人踩坑——选了 stream-json 就是流式
- **`--continue` 与 `-p` 互斥(明确报错,不静默选一条)**:两者走的是不同链路
  (resume 需按会话 meta 重建 provider 与模型,headless 是新建会话),合流要重做 meta 解析,
  与其猜用户意图不如拒绝并提示改用 `--resume <id> -p <任务>`
- **`tool_use` 事件在 onToolEnd 时才发**:`ToolObserver.onToolStart` 拿不到配对的 tool_use id,
  先发就没有 id 可填。代价是"文本增量可能排在它前面那个 tool_use 之前",但配对关系始终正确
- **退出码 3/4 暂不新增**:避免在没有预算能力前先占一个永远返回不了的码位(G15 再补)

## 4. 验收

- 默认 json 输出与改造前**逐字一致**(守护测试锁死整行字符串)
- text 格式只打印最终结果;stream-json 事件序为 init → text → (tool_use+tool_result)×N → result
- tool_result 与 tool_use **同 id**;失败标 `is_error:true`
- 并发回调(8 个虚拟线程)下事件不串行化失败、不丢行——`ToolObserver` 契约要求观察者自保线程安全
- 参数面:`--continue` 可解析;与 `-p` 合用报错;`--output-format` 缺值/非法值/无 `-p` 均报错
- +11 用例(HeadlessOutputTest 8 + CliParseArgsTest 3)
