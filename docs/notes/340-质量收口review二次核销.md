# 340 - 质量收口:外部 review P1/P2 二次核销(轮 R400)

> 阶段三 轮8(质量轨)。对象:`code-review-report-2026-09-10.md` 的 j-claude-code 部分
> 剩余条目。**纪律:每条先核实现状,再决定修或降级记录**——报告基于 R338 写成,
> 期间已有多轮改动,直接当待办是错的。

## 1. 核销台账(逐条实测)

| 条目 | 报告说法 | 实测核销结论 | 处置 |
|---|---|---|---|
| P0 裸 CR 注入 | `DANGEROUS_TOKENS`/`COMMAND_CONNECTOR` 不含 `\r` | 已在 `PermissionGate` 内(notes/315 采纳) | 已闭环,降级核对轮 |
| P1-1 deny 复合旁路 | 拆段后不复查 deny | 已修(每段先过 deny) | 已闭环 |
| P1-2 git 只读白名单 | config/tag/branch/remote 免确认写盘 | 已移出白名单 | 已闭环 |
| P1-3 Bash 双层截断 | 帧尾(`[exit N]`)被切掉 | 已修为 footer 优先 + 总预算分配 | 已闭环 |
| **P1-4 ReadTool OOM** | 1M 上限在全文载入后才生效 | **仍开着**:229MB 文件 / 256MB 堆 → `OutOfMemoryError`(598ms) | **本轮修** |
| P1-5 错误路径响应体未关 | 非 2xx 只读 800 字节就抛,流未 close | 现为 `ofInputStream` + 异常路径显式关闭 | 已闭环 |
| P1-6 孤儿 tool_use | 会话永久 400 | 已修(notes/336) | 已闭环 |
| **P1-7 SSE error 帧重试失效** | overloaded_error 被包成纯 IOException,WithRetry 永不命中 | **仍开着**:实测 `overloaded_error`/`rate_limit_error` 均 NO-RETRY | **本轮修** |
| P1-8 CSI 解析致 Delete 退出 | 只认单字节终结符 | 已修(notes/338) | 已闭环 |
| P1-9 stdio 无超时 + busy 无逃生口 | `readLine()` 裸阻塞 | stdio 读超时已接(notes/335/338) | 已闭环 |
| P1-10 NEW 模式 SSE ofString 全量缓冲 | 流开放时永久阻塞 | 已改 ofInputStream | 已闭环 |
| **P1-11 legacy 超时用跨线程 close** | 与自家 GET 流注释警告的死锁模式矛盾 | **仍开着**:`closeLegacyStream()` 确为 `legacyIn.close()` 跨线程调用 | **本轮修** |
| **P2 MCP close() 不关 legacy 流** | 与 Javadoc 矛盾,连接泄漏 | **仍开着**:`close()` 全文不出现 `legacyIn` | **本轮修** |
| **P2 invokeTool 不捕获 RuntimeException** | 串行路径同款会话卡死 | **仍开着**:只 catch Interrupted/ToolException/IOException | **本轮修** |

**规律**:四轮之后仍有 4 条 P1/P2 开着。报告不是一次性清单,而是**需要逐条复测的账本**;
"已读了报告"≠"已修完"。

## 2. 本轮修复

### 2.1 ReadTool:流式读(修 P1-4)

| 项 | 内容 |
|---|---|
| 触发 | `Files.size > MAX_FILE_CHARS × 2`(2MB)才走流式,小文件路径零开销 |
| 做法 | `BufferedReader` 逐行读,记满 `STREAMING_MAX_LINES`(1M)即停 |
| 不变性 | **堆占用与文件大小无关**;行列表长度恒有界 |
| 行数头 | 截断时写"至少 N 行",**不谎报精确总数** |
| 编码一致性 | 流式路径显式 `CodingErrorAction.REPORT`,使二进制判定与一次性读路径**逐字一致**——不因文件大而改变行为 |
| 实测 | 229MB / `-Xmx256m`:改前 OOM(598ms)→ 改后 `OK len=30011`(224ms) |

**为什么按行截而不按字节截**:调用方要的是"前 N 行",按字节切会把末行切一半、行号错位。
**为什么两条路径都要 REPORT**:默认 `InputStreamReader` 遇非法字节替换成 U+FFFD 而不抛,
会让"这个大文件被当文本读了"与"小文件报错"行为分裂——同一份内容换个大小结论就变了,最不可接受。

### 2.2 SSE error 帧结构化(修 P1-7)

新增 `SseStreamException`,把"可重试性"从消息串里提出来:

| SSE error.type | 等效 HTTP | 可重试 |
|---|---|---|
| `overloaded_error` | 529 | ✅ |
| `rate_limit_error` | 429 | ✅ |
| `api_error` | 500 | ✅ |
| `invalid_request_error` / `authentication_error` / 其他 | 0 | ❌ |

- **刻意不继承 `HttpStatusException`**:后者语义是"HTTP 响应本身是错误码",
  而这里是"HTTP 200 但流里推了错误帧"。混用会让日志出现"HTTP 529"而实际状态码是 200,
  把人带偏。故平级新建,由 `WithRetry` 并列认这两者。
- **顺带补上 OpenAI 侧**:该 Provider 此前**完全不认** `{"error":{...}}` 帧,
  坏帧被当成"没有 choices 的普通帧"跳过,流自然结束后得到一个空 turn——
  用户看到的是"助手莫名回了空内容"。现与 Anthropic 侧同构。
- 实测:`overloaded_error` → retry(874ms)、`rate_limit_error` → retry(804ms)、
  `invalid_request_error` → NO-RETRY。

### 2.3 MCP legacy 流(修 P1-11 + P2)

| 问题 | 修法 |
|---|---|
| `closeLegacyStream()` 跨线程 `BufferedReader.close()` | 新增 `legacyRawIn` 字段,**只关底层原始流**——与 `getRawIn` 路径同一条纪律 |
| `close()` 从不关 legacy 流 | `close()` 末尾调 `closeLegacyStream()` |
| `readLegacyLine()` 直接引字段 | 先取本地引用再提交任务,避免 `close()` 置空后 NPE |

**为什么跨线程 close 是死锁**:`BufferedReader#readLine` 全程持有内部锁,
而 `close()` 会去抢同一把锁。此前只是"侥幸"没出事(java.net.http 的实现细节恰好先断了底层连接)。
靠实现细节活着不是设计,是运气。

### 2.4 invokeTool 兜底 RuntimeException(修 P2)

与 `IOException` 同口径转 `is_error` tool_result,错误文案**带异常类型**
(`工具执行内部错误: NullPointerException: …`)——只报"内部错误"模型无法自我纠正。

**危害不止这一轮失败**:assistant 已带 tool_use 落盘却无配对结果 →
下一次请求必 400 且不可重试。与 notes/336 是同一个坑的另一条入口。

## 3. 刻意不做

- **不动 `OfString` 之外的 MCP 协议面**(协议版本头、SessionExpired 重握手、OAuth state):
  属"功能未接线"而非缺陷,需先定是否真要用 OAuth;不在质量轨夹带
- **不做 UiState 双锁重构**:CME 风险真实但改动面大,收益需先有复现;本轮记录在案
- **不给 TUI 加双击 Ctrl+C 强制退出**:stdio 超时已把"永久挂死"变成"可报错超时",
  逃生口的紧迫性下降;留作候选

## 4. 验收

- `SseStreamExceptionTest` 8 例:三类可重试码位 + 客户端错误反向断言(4 种)
- **等效性断言**:同一语义的 SSE 帧与 HTTP 状态码,`shouldRetry` 判定必须一致
  (防"换个传输方式行为就变了"的分裂)
- `ReadToolStreamingTest` 5 例:超大文件不整体载入、行数头不谎报、行窗仍可用、
  小文件行为逐字不变(反向断言)、二进制在**两条路径**上同款报错
- `AgentLoopToolRuntimeErrorTest` 1 例:工具抛 NPE → `assertDoesNotThrow` +
  循环跑到收尾 + 无孤儿 tool_use + 文案含异常类型
- `HttpTransportLegacyIntegrationTest.closeReleasesLegacyStream`:close 后 `receiveLine` 必抛
  (LEGACY 的 send 是 fire-and-forget POST,观察不到流释放,断言点必须选在读端)
- 实机探针:229MB/256MB 堆 OOM → 正常返回(见 §2.1);+15 用例,590 → 605 绿
