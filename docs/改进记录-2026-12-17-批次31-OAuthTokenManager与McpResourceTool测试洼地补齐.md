# 2026-12-17 批次 31：OAuthTokenManager 与 McpResourceTool 测试洼地补齐

> 基线：`c8ec1c1`（批次 30 后，2762 例 / 2758 通过 / 4 跳过，指令覆盖率 86.8%）→ 本批后 **2767 例（2763 通过 / 4 跳过）**
> 全量 `mvn -B test`：BUILD SUCCESS，JaCoCo 门禁通过，总指令覆盖率 **87.0%**（本地 CSV 42360/48685，分支 75.9%；pre-push 四舍五入差异以推送门禁摘要为准）
> 主源码 114 文件 / 31,116 行；测试 248 文件 / 36,528 行

## 背景

批次 30 后的 JaCoCo 洼地清单里，`OAuthTokenManager`（68.6%）与 `McpResourceTool`（65.2%）缺少关键行为直测：

- `OAuthTokenManager` 没有任何"过期后成功刷新并采用新 token/新 refresh_token/新过期窗口"的测试，刷新失败只靠 `invalidate()` 后的终态间接覆盖；`expiresAt` 使用系统时钟，无法确定性覆盖到期边界。
- `McpResourceTool` 只测了空资源清单描述与文本/二进制读取，未覆盖 resources/resourceTemplates 非空时的 description 生成（含空描述省略括号），也未覆盖 `readResource` 协议错误转为 `ToolException`。

## 本批改动

### 1. `OAuthTokenManager` 可控时钟接缝 + 3 例刷新测试

- 新增包内构造器 `OAuthTokenManager(String tokenEndpoint, String clientId, LongSupplier clock)`；生产构造 `OAuthTokenManager(endpoint, clientId)` 委托为 `System::currentTimeMillis`，行为不变。
- `OAuthTokenManagerTest`（6 → 9 例）：
  - 到期前（`expires_in=10` → 半周期余量 5s）直接返回缓存不刷新；到期瞬间触发刷新，校验表单含 `grant_type=refresh_token`、旧 `refresh_token`、`client_id`；新 token 的 60s 余量边界（`expires_in=120`）内复用、到边界再次刷新且携带轮换后的 refresh_token。
  - 刷新 HTTP 400 失败：错误包装为「OAuth refresh 失败,请重新授权」并保留 HTTP 400 原因；缓存被清空，后续调用不再发请求且提示重新授权。
  - 过期且无 `refresh_token`：直接失效并提示重新授权。
- 定向 PIT（`OAuthTokenManagerTest`）：18 变异，killed 9（50%）→ **17（94%）**，无覆盖 5 → **0**；指令覆盖率 68.6% → **100%**，分支 100%。剩余 1 个存活点为无 refresh_token 分支的 `invalidate()` 调用，对外返回值/错误消息等价。

### 2. `McpResourceTool` description/错误分支 2 例测试

- `McpWrapperToolTest`（7 → 9 例）：
  - 非空 resources + resourceTemplates 的 description 包含 `uri — name (desc)`，空描述不生成空括号；`mcpServerName()` 返回原始 server 名。
  - 空白 uri 仍抛「参数 uri 必填」；`readResource` 返回 JSON-RPC error 时转换为 `ToolException` 并保留错误消息。
- 定向 PIT（`McpWrapperToolTest`）：8 变异，killed 5（63%）→ **8（100%）**，无覆盖 3 → **0**；指令覆盖率 65.2% → **100%**，分支 92.9%。

## 验证结果

- 定向：`OAuthTokenManagerTest` 9 例 + `McpWrapperToolTest` 9 例全绿（本批新增 5 例）；
- 全量：**2767 例（2763 通过 / 4 跳过）**，JaCoCo 门禁通过，`-Xlint:all` 0 告警；
- 全仓指令覆盖率 86.8% → **87.0%**（分支 75.9%）。

## 残余与未决

- 全三包 PIT 基线仍未刷新（旧基线 2026-09-17 保留于 `scripts/pitest.sh` 头部，另记定向复核结果）。
- `OAuthTokenManager` 剩余 1 个 `invalidate()` 等价变异不追杀；`McpResourceTool` 分支覆盖 92.9%，PIT 已 8/8 killed。
- §2.8 输出槽抽象、LICENSE / Release / CI 仍待后续。