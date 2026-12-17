# 2026-12-17 批次 28：测试覆盖补强（WebSearch 与 OpenAI 协议契约）

> 基线：`8ebda79`（批次 27 后，2718 例 / 2714 通过 / 4 跳过，指令覆盖率 85.6%）→ 本批后 **2735 例（2731 通过 / 4 跳过）**
> 全量 `mvn -B test`：BUILD SUCCESS，JaCoCo 门禁通过，总指令覆盖率 **86.5%**（pre-push 实测；本地 CSV 42130/48666 四舍五入约 86.6%，分支 75.1%）
> 主源码 114 文件 / 31,079 行；测试 247 文件 / 35,652 行

## 背景

提升方案 P1「测试升级」中，两个核心协议类长期处在覆盖洼地（按批次 25 后 JaCoCo 数据）：

- `WebSearchTool` 仅 3 个测试、指令覆盖率 54.2%，HTTP 调用成功/失败/空结果/空闲超时路径未被本地夹具覆盖；
- `OpenAICompatProvider` 覆盖率 73.1%，已有测试偏重流式工具调用归集，请求体映射（system / 工具结果拆分 / tools）与 SSE 边界（usage、error、缺 `[DONE]`、坏入参、停因映射）缺少直测。

本批不改变生产行为，只补可测试接缝与真实本地 HTTP 契约测试，不引入 Mockito。

## 本批改动

### 1. `WebSearchTool` 增加端点注入接缝

- 新增包内构造器 `WebSearchTool(HttpClient http, String baseUrl)`，生产构造 `WebSearchTool()` 仍走 `endpoint()`（`JCC_WEBSEARCH_BASE_URL` 或默认 DuckDuckGo HTML 端点），既有包内 `WebSearchTool(HttpClient)` 也仍以 `endpoint()` 为默认。
- `invoke` 与错误文案改用实例字段 `baseUrl`，避免测试为换取端点而修改 JVM 环境变量；错误消息仍提示可用 `JCC_WEBSEARCH_BASE_URL` 更换端点。

### 2. `WebSearchToolTest` 从 3 例扩到 9 例

全部使用 `TestHttpServer`（本地环回随机端口，不联网）：

- 正常搜索结果：query 经 URL 编码拼到端点、带 `jcc-websearch/0.7` UA、输出编号/标题/URL/摘要；
- 空 query 在发请求前拒绝；
- 非 200 返回带状态码、实际端点与配置变量提示的 `ToolException`；
- 无结构化结果的页面返回「无结构化搜索结果」；
- `parseResults`：标题/摘要剥标签与实体解码、`uddg` 跳转解码、非跳转链接保留、无结果返回空、畸形 `uddg` 原样兜底、缺摘要补空串；
- 响应体写到一半卡死：设置 `jcc.api.idle.timeout.ms=250`，断言空闲看门狗在 3 秒内有界抛出可读 `ToolException`。

### 3. 新增 `OpenAICompatContractTest` 11 例

本地 `TestHttpServer` + Authorization 场景路由，覆盖：

- 完整请求体：`system` 首条消息、user 文本、assistant 文本 + 多个 `tool_calls`（`function.arguments` 为 JSON 字符串）、thinking 块丢弃、两个 `tool_result` 拆成独立 `role:"tool"` 消息、剩余用户文本另起 user 消息、`tools` schema、`Authorization: Bearer`、token 上限字段按模型方言落位；
- 空白 system 不生成 system 消息；空工具列表不写 `tools` 字段；
- 工具描述为空白时不写 `description`；
- 无文本 assistant 的 `content` 显式序列化为 `null`；
- `includeUsage()` 默认仅官方端点开启，本地/自建端点关闭，`baseUrl=null` 回退官方默认；
- SSE usage 帧映射到 `Usage.inputTokens/outputTokens`；
- SSE error 帧产出带 `errorType`/可重试判定的 `SseStreamException`；
- 无内容、无停因且缺 `[DONE]` 抛 `StreamIncompleteException`；
- 坏工具入参保留为 `{"_parse_error":"..."}` 而非静默丢参；
- 缺 id 工具调用合成稳定 `call_0`；
- `finish_reason` 映射：`length → max_tokens`、`content_filter` 原样、未知值透传。

### 4. 验证结果

- 定向：`WebSearchToolTest` 9 例 + `OpenAICompatContractTest` 11 例，20/20 通过；
- 全量：**2735 例（2731 通过 / 4 跳过）**，JaCoCo 门禁通过，`-Xlint:all` 0 告警；
- 覆盖率（JaCoCo CSV 指令口径）：`WebSearchTool` **54.2% → 91.8%**（435/474，分支 66.7%）；`OpenAICompatProvider` **73.1% → 93.3%**（1191/1277，分支 76.1%）；全仓 **85.6% → 86.5%~86.6%**（pre-push 实测 86.5%，本地 CSV 42130/48666 四舍五入 86.6%，分支 75.1%）。

## 残余与未决

- 本批测试是针对现有行为的契约/边界覆盖，未做变异验证；后续可用 PIT 刷新基线（当前 `scripts/pitest.sh` 头部仍记录 2026-09-17 的 1922 mutants / killed 57% / strength 66%）。
- `WebSearchTool` 默认端点未做真实联网验证（按既有约定留给用户真实终端）；env 分支不可注入，由 `endpoint()` 与默认逻辑保证。
- 生产代码改动仅限 `WebSearchTool` 的可测试接缝，语义不变；§2.8 输出槽抽象、LICENSE / Release / CI 仍待后续。