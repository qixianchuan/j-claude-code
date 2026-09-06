# 30 · ToolSearch 官方设计学习(方向 A3)

> 学习记录(2026-09-06)
> 目的:工具多了之后模型选错/漏选工具,官方如何解决;给 jcc 收敛出可落地方案。
> 输入:官方 Tools reference(ToolSearch 工具描述)+ MCP 文档(Scale with tool search)+ 社区 issue(anthropics/claude-code#4118)。

---

## 1. 官方设计:两个层面

**层面 A——工具延迟加载(deferred tools)**
- 场景:MCP server 暴露几十上百个工具,全量 schema 每轮塞上下文不现实
- 做法:server 可把大部分工具标记为"延迟",只把少量常用工具(eager)进初始 schema;
  模型需要时,通过 ToolSearch 按名字/描述检索,命中的工具才"加载"进会话可用集
- 配套:`tools/list_changed` 通知 → 刷新工具清单(官方 2.1.0 起支持,但见 §3 缺陷)

**层面 B——ToolSearch 工具本身**
- 官方内置工具 `ToolSearch`:"Searches for and loads deferred tools when tool search is enabled"
- 交互:模型认为当前缺某能力 → 调 ToolSearch(query) → 返回匹配工具(名称+描述+已加载/可加载)→ 加载后即可按正常工具调用
- 系统提示里会告知模型"存在未加载工具,可用 ToolSearch 查找"(对我们:把该提示加进系统提示词的工具纪律段)

## 2. 官方实现缺陷(issue #4118,如实记录)

- ToolSearch 索引是**会话开始时的静态快照**:server 中途 list_changed 提升新工具后,
  同一会话内 ToolSearch 搜不到;新开会话/手动重连才生效(SDK 层刷新了,应用层没传播)。
- 启示:**我们不做动态刷新快照**,连接时一次快照即可(与现有"启动连 MCP 注册工具"一致),
  无此缺陷负担。

## 3. jcc 现状与差距

| 项 | jcc 现状 |
|---|---|
| 工具规模 | 7 内置 + 每 MCP server 若干;总量一般 < 50 |
| schema 发送 | **全量每次发**(TurnRequest.tools = tools.specs()) |
| 搜索 | 无 |

**规模判断**:当前总量小,全量发送没问题;ToolSearch 的价值随工具数增长(官方推荐几十+
启用)。做"原生级"延迟加载(改 Transport/TurnRequest 支持 deferred)过度设计;
收敛为**内置 ToolSearch 帮助工具**(见 D1~D4)。

## 4. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 内置 `ToolSearch` 工具(轻量) | 参数 `query`:匹配**工具名 + 描述**子串(不区分大小写);返回匹配工具名+描述列表(附内置/MCP server 来源);无匹配 → 明说"未找到,可用工具是:…全量名" |
| D2 | 不进 schema 全量 | ToolSearch 是**帮模型找工具**,不是"额外可执行动作"——但官方做法是把它作为工具暴露给模型(模型主动查)。对齐:注册为真工具(只读,auto-allow) |
| D3 | 系统提示补一句 | 工具纪律段加:"工具很多找不到时,先调 ToolSearch(query) 查可用工具再选" |
| D4 | 不做 deferred/延迟加载 | 全量 schema 仍每次发(规模 <50 合理);list_changed 动态刷新不做(官方实现也有缺陷,notes §2)——记录为规模增长时的升级路径(>100 工具时再评估) |
| D5 | 只读匹配 | 纯字符串匹配(名称/描述 contains),不引 embedding/语义检索(NFR-7 依赖最小) |

**范围克制结论**:任务名"工具搜索/描述过滤"落地为 **ToolSearch 内置只读工具 + 系统提示引导**;
架构级延迟加载留作规模升级项(记开放)。

## 5. 落地映射

| 学到 | 落地 |
|---|---|
| 官方 ToolSearch 按描述检索 | ToolRegistry.list() + 新 ToolSearchTool(名称/描述 contains 匹配) |
| 系统提示引导 | SystemPrompts.DEFAULT 工具纪律段补一句(或 build 时拼) |
| deferred 不做 | SRS 记"工具规模 <100 全量发送;超限升级路径=延迟加载" |

## 6. 验证

- 单测:query 命中名称/描述;大小写不敏感;无匹配提示含全量清单;多 MCP server 来源标注。
