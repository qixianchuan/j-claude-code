# ADR-010:MCP resources/prompts 消费(工具化包装)

> 状态:已接受(设计)· 2026-09-06
> 关联需求:SRS FR-52 扩展(v0.3+)、ADR-006(stdio 基线)、ADR-009(HTTP 传输)
> 依据:notes/21(MCP spec 2025-06-18 resources/prompts 精读)

## 背景

客户端现只消费 MCP **tools**(ADR-006/009)。官方三大 server 特性中 resources(上下文数据)
和 prompts(提示模板)未消费。本轮把它们接进来,扩展工具面。

## 决策

1. **resources 与 prompts 一律"工具化暴露"**,不预加载、不做斜杠命令:
   - 新工具 `mcp_<server>_read_resource`(参数 `uri`;description 附可用资源列表与模板提示)
   - 新工具 `mcp_<server>_get_prompt`(参数 `name` + 可选 `arguments`)

> **命名校正(2026-11-14,第 4 批文档轮)**:上面两条工具名**多了 `mcp_` 前缀**,与实现不符。
> 实际注册名是 `<server>_read_resource` / `<server>_get_prompt`(与 `ADR-006` §"`<server>_<tool>`"
> 一致),见 `McpResourceTool.java` / `McpPromptTool.java`。**写 `deny`/`allow` 规则时必须用真实名**,
> 按本 ADR 原文写 `mcp_x_read_resource` 不会命中。
   - 理由:与现有 McpTool 消费模式一致,模型自主按需调用;预加载不可控(可能超大),
     斜杠命令把交互负担推给用户(notes/21 §1.4/§2.3)。
2. **capability 门**:握手后读 `capabilities.resources` / `capabilities.prompts`;
   未声明 → 不注册对应工具;声明 → 注册。调用前不再重复检查。
3. **McpClient 扩展新方法**(Transport/JsonRpcClient 零改动):
   `listResources()` / `readResource(uri)` / `listPrompts()` / `getPrompt(name, args)`。
4. **文本消费,二进制跳过**:只处理 `text` 块;image/audio/`blob` 资源跳过并在结果标注
   "(含 N 个非文本块,已跳过)"。prompts 的 `resource` 类型内容递归取 text。
5. **权限**:
   - list 类(资源列表/提示词列表)→ 只读,自动放行
   - `read_resource` → **ASK**(读 server 侧数据,内容不可知,类比 cwd 外文件)
   - `get_prompt` → 自动放行(模板是 server 公开的)
6. **不做**(范围克制):订阅与变更通知、分页追页(单页足够,nextCursor 记开放项)、
   二进制内容、annotations 过滤、completion API。

## 备选与理由
- 预加载全部资源进 system prompt:体积不可控、隐私风险 → 否。
- 斜杠命令 `/mcp read <uri>`:多一层交互,agent 形态下模型自主调用更顺 → 否。
- 单工具 `mcp_<server>_read_resource` 让模型传 uri,而非为每个资源注册一个工具:
  资源数量不定,动态注册工具会污染 schema → 单工具+uri 参数。

## 后果
- 新增 2 个工具类型(McpResourceTool/McpPromptTool,或并入 McpTool 的 kind 分支);
  McpClient +~150 行;FakeMcpServer/集成测试扩展覆盖。
- 一个 server 同时有 tools+resources+prompts 时,工具面板条目 = tools + 至多 2 个包装工具。
- 权限门新增 read_resource ASK 规则(permission 路径:MCP read_resource → ASK)。
