# 2026-12-17 批次 34：McpTool 与 McpPromptTool 适配层补测

> 基线：`64cf342`（批次 33 后，2789 例 / 2785 通过 / 4 跳过，指令覆盖率 87.3%）→ 本批后 **2793 例（2789 通过 / 4 跳过）**
> 全量 `mvn -B test`：BUILD SUCCESS，JaCoCo 门禁通过，总指令覆盖率 **87.5%**（本地 CSV 42637/48724，分支 76.8%；pre-push 四舍五入差异以推送门禁摘要为准）
> 主源码 114 文件 / 31,151 行；测试 250 文件 / 37,081 行

## 背景

第 31 批已补齐 `McpResourceTool`，但 MCP 适配层其余两类仍偏低：`McpTool` 77.9%（定向 PIT 28/48、无覆盖 8）、`McpPromptTool` 77.7%（PIT 4/7、无覆盖 2）。注册名长度预算/字符边界、碰撞告警（跨 server 与同 server）、按净化名注销、归属识别，以及提示词清单描述、对象 arguments 透传均无直测。

## 本批改动（只新增测试，不改生产代码）

`src/test/java/dev/jclaudecode/mcp/McpWrapperToolTest.java` 9→13 例：

- **注册名净化边界**：`registeredToolName` 覆盖 null/空白回退 `unnamed`、边界合法字符 `azAZ09_-`、非法字符逐个替换（含分隔符）、server 40 + 分隔符 + tool 87 的 128 总长预算，以及 server 恰好 40 不截断 / 41 截断。
- **归属识别**：`serverNameOf` 覆盖 `McpTool`/`McpResourceTool`/`McpPromptTool`、null 与普通非 MCP Tool；`McpTool.mcpServerName()` 与 `McpPromptTool.mcpServerName()`。
- **注册/注销生命周期**：捕获 stderr 验证首次注册无告警、跨 server 净化同名冲突告警（含双方原始名）且后注册覆盖、同 server 内工具净化后同名告警；`unregister` 按净化名注销成功、重复注销返回 false。
- **`McpPromptTool` 契约**：非空提示词清单 description（含描述用 ` — `，空描述不生成分隔符）；对象 `arguments` 真实透传到 `prompts/get` 请求；协议错误转换为 `ToolException` 并保留消息。

## 验证结果

- 定向：`McpWrapperToolTest` 13/13 通过；
- 全量：**2793 例（2789 通过 / 4 跳过）**，JaCoCo 门禁通过，`-Xlint:all` 0 告警；
- 覆盖率：`McpTool` 77.9% → **94.5%**（222/235，分支 97.7% 43/44），`McpPromptTool` 77.7% → **100%**（157/157，分支 100%）；全仓 87.3% → **87.5%**。
- 定向 PIT：`McpTool` 28/48（58%，无覆盖 8）→ **45/48 killed（94%，无覆盖 0）**；`McpPromptTool` 4/7（57%，无覆盖 2）→ **6/7 killed（86%，无覆盖 0）**。

## 残余与未决

- `McpTool` 剩 3 个存活变异：40 字符 server 下不可达的 `budget < 1` 兜底分支（等价）、`serverNameOf(null)` 守卫（移除后 instanceof 自然为 false，等价）。
- `McpPromptTool` 剩 1 个存活：`arguments` 非对象归一 null 的分支，`McpClient.getPrompt` 内部已二次判定 `isObject()`，对外行为等价。
- 全三包 PIT 基线仍未刷新；§2.8 输出槽抽象、LICENSE / Release / CI 仍待后续。