# 21 · MCP resources/prompts 消费学习

> 学习记录(2026-09-06)
> 目的:消费官方 MCP server 特性的后两个(resources/prompts),此前只吃 tools(notes/15/20)。
> 输入来源:MCP 官方 spec 2025-06-18 server/resources + server/prompts 精读。

---

## 1. Resources:服务端向模型提供上下文数据

### 1.1 定位与交互模型
- **应用驱动**(application-driven):host 决定如何把资源纳入上下文(树/列表选择、启发式自动包含)
- 资源由 **URI** 唯一标识(`file://` / `https://` / `git://` / 自定义 RFC3986)
- 我们现状:无任何资源消费 → 本轮范围是"把资源读进来当上下文"

### 1.2 协议消息
| 方法 | 请求 | 响应要点 |
|---|---|---|
| `resources/list` | {cursor?} | {resources:[{uri,name,title?,description?,mimeType?}], nextCursor?}(分页) |
| `resources/read` | {uri} | {contents:[{uri,mimeType?,text 或 blob(base64)}]}(text/binary 二选一) |
| `resources/templates/list` | {cursor?} | {resourceTemplates:[{uriTemplate(RFC6570),name,description?}]}(参数化资源) |
| `notifications/resources/list_changed` | — | server 声明 listChanged 时发(我们不订阅,忽略) |
| `resources/subscribe` + updated | {uri} | 订阅单个资源变更(我们不做) |

### 1.3 关键语义
- **capability**:server 必须声明 `resources`;subscribe/listChanged 可选。握手时读 capabilities.resources 判断是否支持
- **annotations**(audience/priority/lastModified):给客户端的排序/过滤提示——可选,先忽略
- **错误码**:资源不存在 -32002;内部错误 -32603
- **binary**:blob 是 base64;v0.3 只消费 text,mimeType 为 image/* 等二进制跳过
- **安全**:server 必须校验 URI、敏感资源做访问控制;客户端不主动枚举敏感资源

### 1.4 对 jcc 的意义
- 有用的资源形态:数据库 schema、项目文档、配置文件等 server 侧上下文
- **消费方式决策点**:MCP 的资源如何进入对话?
  - A. 预加载:连接时把全部资源塞进 system prompt —— 不可控(可能超大),否
  - B. **工具化**:把"读资源"暴露为工具(如 `mcp_<server>_read_resource`),模型按需调用 —— 与 tools 消费一致,推荐
  - C. 显式读取:用户斜杠命令触发 —— 交互负担,否
- 结论:**B:包装成工具**,模型自主决定何时读哪个 URI;与现有 McpTool 模式复用

---

## 2. Prompts:服务端提供可复用提示模板

### 2.1 定位
- **用户控制**(user-controlled):官方定位是"用户在 UI 里显式选择",典型如斜杠命令
- 不是给模型自动发现的工具,是给用户/host 调用的模板

### 2.2 协议消息
| 方法 | 请求 | 响应要点 |
|---|---|---|
| `prompts/list` | {cursor?} | {prompts:[{name,title?,description?,arguments:[{name,description?,required?}]}], nextCursor?} |
| `prompts/get` | {name, arguments:{k:v}} | {description?, messages:[{role,content}]} |

- **content 类型**:text / image(base64) / audio(base64) / resource(内嵌资源引用)
  —— v0.3 只消费 text;image/audio 跳过;resource 内容递归展开为文本
- 错误:无效 name / 缺必填参数 → -32602;内部 -32603
- capability:`prompts`(listChanged 可选);未声明则不调

### 2.3 对 jcc 的意义
- 形态 = 可参数化模板,产出 role+text 消息序列
- **消费方式**:斜杠命令式(`/mcp <server> <prompt> [args]`)太重;最自然 = 包装为工具,
  模型调用 `prompts/get` 拿回模板渲染结果,作为文本注入当前回合
- 与 Claude Code 的 `/` 命令生态理念一致,但模型自主调用更贴合 agent 形态

---

## 3. 与现有架构的接缝(复用优先)

| 现有组件 | 本轮复用 |
|---|---|
| McpClient(tools 消费 + 握手) | 扩展:握手读 capabilities;新增 listResources/readResource/listPrompts/getPrompt |
| McpTool(Tool 适配) | 模式复用:资源/提示词也包成 Tool(readOnly 语义见下) |
| Transport/JsonRpcClient | 零改动(纯新方法,走既有 call) |
| FakeMcpServer/集成测试 | 扩展握手 capability + 响应这几个方法 |

## 4. 权限语义(映射权限门)

| 资源/提示词操作 | 性质 | 权限处理 |
|---|---|---|
| 列列表(list) | 只读 | 自动放行 |
| 读资源内容(read) | 读 server 侧数据 | **ASK**(内容不可知,类比 cwd 外文件;读一次记会话) |
| 取提示词(get) | 读模板 | 自动放行(模板是 server 公开的) |
| 工具调用权限 | 不变 | McpTool readOnly=false → ASK(notes/15) |

## 5. 落地映射

| 学到 | 落地 |
|---|---|
| capabilities 协商 | McpClient 握手后存 capabilities;list/get 前检查对应 capability 存在 |
| resources/list+read | McpClient 新方法 + 包装工具 `mcp_<server>_read_resource`(参数:uri,可带 list 提示) |
| resources 模板 | `resources/templates/list` 列出供模型发现(工具 description 里附可用 URI 模板) |
| prompts/list+get | 包装工具 `mcp_<server>_get_prompt`(参数:name+可选 arguments) |
| 文本消费 | 只消费 text 块;image/audio/二进制资源跳过(标注"非文本已跳过") |
| 分页 | 单页足够(默认 server 条目少);nextCursor 存在时先取前页,不追页(记开放项) |
| 订阅/变更通知 | 不做(单向轮询足够) |

## 6. 边界与范围(克制)

**做**:list/read resources、list/get prompts(均经 capability 检查)、text 消费、工具化暴露。
**不做**:订阅与变更通知、二进制内容、分页追页、annotation 过滤、completion API。
理由:我们消费场景是"模型按需取上下文",订阅/二进制/追页收益低,先不做。
