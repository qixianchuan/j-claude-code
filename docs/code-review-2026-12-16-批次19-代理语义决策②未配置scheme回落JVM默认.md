# 分期分批 Code Review · 第 19 批：§3.2 代理语义决策② —— 未配置 scheme 回落 JVM 默认

> 审查基线：`3ea4869`（0.7.0，测试 2683 例）→ 本轮后 **2684 例（2680 通过 / 4 跳过）**
> 范围：OPEN-ITEMS §3.2 待拍板决策「`JCC_*` 代理变量是"完全接管"还是"只覆盖显式配置的 scheme"」
> 与 §2.6 前半「`OAuthFlow` / `ProxySettings` 的系统属性组合」。
> 按用户"不需要我拍板，按你的思路推进"的授权，本批**采用决策②**：
> **`JCC_*` 只覆盖显式配置的 scheme，未配置的 scheme 沿用 JVM 默认选择器**（`-Dhttps.proxyHost` /
> `java.net.useSystemProxies` 等继续生效）；同时保留两条硬约束：**回环恒直连**、**`NO_PROXY` 命中先于回落**。
> 结论：`ProxySettings.Selector` 增加 `jvmDefault` 回落；改既有断言 `unconfiguredSchemeFallsBackToDirect`
> 为 `unconfiguredSchemeFallsBackToJvmDefault`（真正安装假 JVM 默认选择器避免"假绿"）并新增 NO_PROXY 叠加用例；
> 旧实现 2 失败 → 恢复后全绿。
> 当前态以 [`OPEN-ITEMS.md`](OPEN-ITEMS.md) 为准。

---

## 0. 怎么决策的（§3.2 选项②）

| 选项 | 行为 | 问题 |
|---|---|---|
| ① 完全接管（旧现状） | 任一 `JCC_*`/通用代理变量非空即返回自定义 `Selector`；某 scheme 未配置时直接 `NO_PROXY`，`-Dhttp(s).proxyHost` 全部失效 | 只配 `http_proxy` 时 https 目标被强制直连；只配 `NO_PROXY` 时白名单外目标也被强制直连（批次 3 C3 挂账） |
| **② 只覆盖显式 scheme（已选）** | 自定义 `Selector` 对显式配置的 scheme 仍按 JCC 优先级选代理；未配置的 scheme **先判回环/NO_PROXY（命中恒直连）**，未命中则委托 `ProxySelector.getDefault()` | 需要改既有测试 `unconfiguredSchemeFallsBackToDirect` 的语义前提（旧测试编码的是①），必须安装假默认选择器避免测试环境无系统属性代理时的"假绿" |

选 ② 的理由：与「未配置任何代理变量时回落 JVM 默认」的既有行为一致，语义统一；修复 C3（只配 `NO_PROXY`
系统属性代理失效）和"只配 http_proxy"场景；不改任何环境变量名/优先级，不涉安全边界（回环/NO_PROXY 先判）。

---

## 1. 改动（1 个生产文件 + 1 个测试文件 + 文档）

| 文件 | 改动 | 说明 |
|---|---|---|
| `net/ProxySettings.java` | 类 Javadoc 新增「未配置 scheme 的回落（§3.2 决策②，第 19 批）」段；`fromEnvMap` 构造 `Selector` 时传入 `ProxySelector.getDefault()`；`Selector` 新字段 `jvmDefault`（构造器多一参，包内唯一调用点）；`select` 在 `addr == null` 时不再返回 `NO_PROXY`，改为 `jvmFallback(uri)`：委托 `jvmDefault.select(uri)`，`null`/空/`RuntimeException`/自引用保守回落 `NO_PROXY`；回环与 `bypasses(noProxy)` 仍在最前面先判 | 全部变量未设置时仍直接返回 `ProxySelector.getDefault()`（`unsetEnvFallsBackToJvmDefaultSelector` 不变）；显式配置的 scheme 优先于 JVM 默认 |
| `test/.../net/ProxySettingsTest.java` | ① 既有 `unconfiguredSchemeFallsBackToDirect` 改写为 `unconfiguredSchemeFallsBackToJvmDefault`：安装"仅 https 返回 `sys-p:3128`"的假 `ProxySelector`（`setDefault` + `finally` 恢复），断言未配置的 https 走 `sys-p:3128` 而显式配置的 http 仍走 `http-p:8080`；② 新增 `noProxyRulesOverrideJvmDefaultAndLoopbackStaysDirect`：假默认选择器对所有 URI 返回 `sys-p:3128`，只配 `JCC_NO_PROXY=internal.dev` 时 —— `internal.dev` 直连（NO_PROXY 先于回落）、`api.anthropic.com` 走 `sys-p:3128`（修复 C3）、`127.0.0.1` 直连（回环硬规则先于回落） | 测试用假默认选择器真正断言回落语义，不依赖运行环境是否有系统属性代理 |

---

## 2. 先红后绿

把 `ProxySettings.java` 临时改回 HEAD（`3ea4869`）版本，跑 `ProxySettingsTest`（`-Djacoco.skip=true`）：

- **旧实现：Tests run: 16, Failures: 2**
  - `unconfiguredSchemeFallsBackToJvmDefault:127 expected: <HTTP> but was: <DIRECT>`
  - `noProxyRulesOverrideJvmDefaultAndLoopbackStaysDirect:160 expected: <HTTP> but was: <DIRECT>`
  - 其余 14 例（含 `ProxySettingsAuditTest`、`DoctorTest` 不在本次定向）不变
- **恢复本轮实现后：Tests run: 16, Failures: 0**；`ProxySettingsTest` 16 + `ProxySettingsAuditTest` 4 + `DoctorTest` 12 = 32/32 绿

---

## 3. 验证

| 项 | 结果 |
|---|---|
| 定向（3 类 32 例） | `ProxySettingsTest` 16 + `ProxySettingsAuditTest` 4 + `DoctorTest` 12 —— 全绿 |
| 先红后绿 | 旧实现 `ProxySettingsTest` 2 失败（expected HTTP but was DIRECT）→ 恢复后 16/16、定向 32/32 绿 |
| 全量 `mvn -B test`（PATH 含 git） | **Tests run: 2684, Failures: 0, Errors: 0, Skipped: 4** · BUILD SUCCESS · JaCoCo 门禁通过 |
| 既有测试删除 / 弱化 | 仅改写 1 条旧语义断言（`unconfiguredSchemeFallsBackToDirect` → `unconfiguredSchemeFallsBackToJvmDefault`，决策②批准）；其余 15 例与 Audit 4 例原样保留 |
| 文档同步 | 本报告；`OPEN-ITEMS.md` 头部 + §0 + §2.6 + §3.2 + §4；`README.md` / `README.en.md` / `USAGE.md` 代理行；`docs/notes/41-env清单.md`；`docs/srs.md`；`docs/工程记录-迭代过程.md` |

---

## 4. 确认健康 / 不改 / 已知限制

- `unsetEnvFallsBackToJvmDefaultSelector`：三者都未设置时仍 `assertSame(ProxySelector.getDefault(), ...)` 全绿
- `jccPrefixWinsOverStandardNames`、`noPortProxyActuallyRoutesThroughProxy`、`httpsAndHttpTargetsUseRespectiveProxy`、`noProxyRulesHonored`、`wildcardNoProxyDisablesEverything`、`loopbackAlwaysDirectEvenWithProxy`、`ProxySettingsAuditTest` 4 例全绿（NO_PROXY 扩展规则/CIDR/host:port 不受影响）
- `describe()` / 凭据掩码 / 凭据解析逻辑未动；`DoctorTest` 12 例全绿
- **已知限制（如实记录）**：`jvmFallback` 捕获 `RuntimeException` 保守回落直连；JVM 默认选择器返回多代理列表时原样透传（不裁剪）；`NO_PROXY` 只作用于 JCC `Selector` 自己判断的 host（委托给 JVM 默认后由其自身规则决定，与旧"未配置变量时完全交给 JVM 默认"同口径）
- OPEN-ITEMS §2.6 剩余后半 `pollPush` 阻塞等待（notes/42 D1 口径）仍挂账；§2.4 / §2.8 / §3.4~3.7 未动；11-01 §5.5 遗留两项测试基建未动

---

## 5. 交付清单

- [x] §3.2 决策②落地：未配置 scheme 回落 JVM 默认选择器（回环/NO_PROXY 先判，显式 scheme 优先）
- [x] `ProxySettingsTest` 改写 1 例 + 新增 1 例（假默认选择器，避免假绿）
- [x] 旧实现 2 失败 → 恢复后全绿；全量 2684 例（2680 通过 / 4 跳过），JaCoCo 门禁通过
- [x] `OPEN-ITEMS.md`（§0 基线 / §2.6 部分收口 / §3.2 已决策② / §4 追加）、`README.md` / `README.en.md` / `USAGE.md` / `docs/notes/41-env清单.md`、`docs/srs.md`、`docs/工程记录-迭代过程.md`
- [x] 提交 + 推送（`git ls-remote origin refs/heads/master` 与本地 `rev-parse HEAD` 比对）