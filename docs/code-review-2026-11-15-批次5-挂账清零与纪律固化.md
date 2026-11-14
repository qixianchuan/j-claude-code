# 分期分批 Code Review · 第 5 批：挂账清零与纪律固化

> 日期：2026-11-15
> 基线：`4520a90`（第 4 批 / 四批收官）· 2560 测试全绿 → **2568 全绿**
> 主题：清 `OPEN-ITEMS.md` §2 里**可控的 P2/P3 挂账**，并把 §6 建议的纪律测试**全部落地、做成零豁免**
> 结果：修 6 项挂账 + 落地 3 条纪律测试 + 新增 8 个测试；**两条 P0/P1 根治专项仍按原议单独立项**

---

## 0. 为什么第 5 批做这个

第 4 批建了 `OPEN-ITEMS.md` 作为单一挂账来源，§2 里留了 12 项技术挂账、§6 里留了 3 条"建议做成纪律测试"。
本批的原则：**能修的当场修、能钉成测试的当场钉，别让挂账变成永久装饰**。但 §1 的两条 P0/P1 保持原议 —— 它们要动 `pom.xml`、启动路径、`net/` 所有权，塞进常规轮次只会又变成半成品（批次 3 的教训）。

---

## 1. A 路 · 环境变量收敛成单一来源 + 源码扫描纪律测试

### 1.1 源码实扫结果

扫 `src/main/java` 全部 **108 个 .java**，覆盖 `System.getenv("X")` 与所有 helper（`readEnv` / `readEnvFrom` / `envLong` / `envInt` / `firstNonBlank` / `readTimeout` / `fromEnvMap` 等）、map `.get` / `getOrDefault` / `containsKey`、`static final String` 常量定义；剔除注释行、无参整表遍历、机密名片段、前缀常量。

| 分类 | 计数 |
|---|---|
| 源码实读键（比对集合） | **55**（42 `JCC_*` + 6 `ANTHROPIC_*/OPENAI_*` + `NO_COLOR` + 6 代理兼容名） |
| shell 脚本变量（单独归属） | 4（`scripts/pre-push-check.sh` / `pitest.sh`） |
| **权威清单条目合计** | **59** |

旧历史快照只有 13 行 → **新增 46 项**。`JCC_TRUST_PROJECT_PERMISSIONS`（第 4 批修过的"文档声明但源码不读"）确认源码无读取，未动。

### 1.2 四处文档

| 文件 | 改动 |
|---|---|
| `docs/notes/41-env清单.md` | 历史快照段**原样保留**；新增「当前权威清单」章节 + 59 行表格（变量 / 读取位置 file:line / 说明 / 默认值）+ 归属说明 |
| `README.md` | 环境变量表加口径行"权威清单见 `41-env清单.md`，本表只列常用项"，补 15 行 |
| `USAGE.md` | 同样口径行；表由 11 行（含 1 行重复 `ANTHROPIC_MODEL`）重写为 47 行，删重复 |
| `.env.example` | 补 7 个分组、33 个常用项；已有项未重复（47 个赋值行、0 重复） |

### 1.3 `EnvVarDocDisciplineTest`（3 例，根治"清单反复过期"）

- 从 `src/main` 正则抽键，与 `41-env清单.md` 的「当前权威清单」章节表格**双向比对**：源码有清单无 / 清单有源码无**都红**，报排序后的精确变量名。
- 只解析权威章节（历史快照段不参与）；`@BeforeAll` 有仓库根前置断言。
- `EXEMPT` 白名单 9 项逐条写中文理由：无参 `getenv()`、4 个 shell 变量、`user.home`/`HOME`/`PATH`/`TEMP`。`NO_COLOR` 已收录且属源码 55 键，**不在豁免**。
- `scannerActuallyFindsEnvKeys` 自检防"零命中假绿"。

**先红后绿**：只加测试时 `3 run / 2 Failures`，`sourceAndDocAreInSync` 精确报出 **55 个缺失变量名**、章节缺失另 1 条；清单更新后 `3 / 0`。

---

## 2. B 路 · 5 项可控挂账

| 项 | 修法 | 测试 |
|---|---|---|
| **B1 §2.2** `Timeouts` idle/stdio 超大值让看门狗永不触发 | 新增 `MAX_WATCHDOG_MS = 600_000`（10 分钟，与 `DEFAULT_RESPONSE_MS` 同量级）+ `clampWatchdog` 单一出口：`0` 原样放行（禁用语义），`v<0 或 v>MAX` **回退本档默认值**，其余原样。四个返回点共用一处。**只改 `Timeouts.java`，未动 `IdleGuard`**（"看门狗依赖调用方 close"是其明写的有意识取舍） | 新增 2 例：边界矩阵（`0/-1/abc/12x/MAX/超大`）+ "MAX 被钳回后 `IdleGuard.wrap` 必须真的启用看门狗"。测试侧**独立钉住** `SANE_UPPER_BOUND_MS`，刻意不引用生产常量防假绿 |
| **B2 §2.5** `SseFrameParser` 不剥离行尾 `\r` | `feedLine` 判空前剥**尾部单个** `\r`（不用 `replaceAll`，避免篡改 data 内容中间的 `\r`），Javadoc 同步 | 把 `carriageReturnIsStrippedFromValues` 的期望从"按当前错误行为"改为正确值（**保留用例名与覆盖意图**，属修正固化错误断言，非削弱）；新增"内容中间 `\r` 不被剥"防过度剥离 |
| **B3 §2.11** `Main.java` 退出码 Javadoc 漏 4/5 | 补 `4`=预算超限（`budget_exceeded`）、`5`=`--json-schema` 不合规，措辞对齐 `Cli.java:997/:1004`。**只补 Javadoc，实现未动** | 纯注释，豁免先红后绿 |
| **B4 §6** `HelpParityDisciplineTest` | 运行时 `ByteArrayOutputStream` 捕获真实 `Cli.help(out)` 产出，钉住命令名覆盖（比源码扫描稳）。**只钉名字覆盖，不钉逐字文案相同**（两端 help 不同源是 §2.8 挂账的结构性取舍） | 1 例 + 自检（names 非空且 ≥20） |
| **B5 §6** `ToolDocDisciplineTest` | 从 `Cli.defaultTools()` + 条件注册 + 各 `Tool.spec().name()` 抽 **14 个真名**（不硬编码），与 README/USAGE 工具表首列做**大小写敏感**双向比对；排除 MCP 动态工具 | 1 例 + 两表各 14 行的自检 |

**B1/B2 先红后绿**：B1 `6 run / 2 Failures`（`Long.MAX_VALUE` 返回原值超范围）→ `15 / 0`；B2 `15 run / 1 Failure`（期望无 `\r`、实际带 `\r`）→ `15 / 0`。

**B5 实证捕获一个残留漂移**：`USAGE.md:120` 写 `**Goal**`、源码真名是 `goal`（第 4 批只修了 README）。B 路按约束只报告未改文档，用 `KNOWN_USAGE_EXTRA/MISSING` 登记豁免。

---

## 3. 主审追加：把两处「登记豁免」变成**零豁免**

B 路交付后我做了两处收口 —— 原则是**能修的文档漂移当场修掉，别用豁免把它钉成常态**：

### 3.1 `USAGE.md` 的 `Goal` → `goal`

- 修 `USAGE.md:120`（工具表首列）与 `:123`（注册时机说明）两处。
- 同步**删掉** `ToolDocDisciplineTest` 的 `KNOWN_USAGE_EXTRA` / `KNOWN_USAGE_MISSING` 两个集合，USAGE 断言改成与 README 一样的 `assertEquals(Set.of(), minus(...))` 严格双向零差异；类注释补演进说明。

### 3.2 REPL help 补 `/quit` 别名

- B4 初版为别名 `/quit` 登记了"别名→主名等价覆盖"豁免（help 只列主名 `/exit`）。
- 我在 `Cli.help` 的 `/exit` 行补成 `"/exit 退出(别名 /quit)    /model ..."`，然后**重写 `HelpParityDisciplineTest` 为零豁免**：`SlashCommands.names()` 里**每个名字（含别名）**都必须逐字出现在 help 文本里，`assertEquals(Set.of(), missing)` 报精确名字。
- 删掉 `aliasToPrimary` 那套等价建模与相关 import，类注释写清"零豁免口径"及理由。

定向验证 `HelpParity / ToolDoc / EnvVarDoc / HelpText / BranchNoticeIntegration` → **30 / 30 全绿**。

> 这两处是本批最想留下的东西：纪律测试的价值全在"没有例外"。第 4 批 §6 特意警告过"别用无效实现把错误结论钉死"，反过来也一样 —— **别用豁免清单把已能修的漂移钉成常态**。

---

## 4. `OPEN-ITEMS.md` 同步

按"单一来源"的维护纪律，修完只改本文件：

- 头部「同步于」更新为第 5 批
- §2 的 `2.2 / 2.5 / 2.9 / 2.10 / 2.11 / 2.12` 状态列改为 `✅ 已修(第5批)`，表前加收口说明
- §6 标题由「建议做成纪律测试（治理项，未实现）」改为「**第 5 批已落地 3 条**」，三条逐一标 ✅ 与用例数，第 4 条"明确不建议"仍有效

**仍挂账**（未动）：§1 两条 P0/P1 根治专项、§2.1 `rawPost` 限流（独立专项）、§2.3 `:503` 清零吞取消、§2.4 `Future.get` 无超时、§2.6 OAuth/Proxy 组合、§2.7 Hooks 外层注入、§2.8 输出槽抽象、§3 的 7 个待拍板决策。

---

## 5. 验证

```
JAVA_HOME=D:/software/jdk-21.0.2 /c/tools/apache-maven-3.9.9/bin/mvn -B test
→ Tests run: 2568, Failures: 0, Errors: 0, Skipped: 4
→ BUILD SUCCESS · All coverage checks have been met
```

`2568 = 2560（基线） + 3（EnvVarDoc） + 5（B 路）`，数量吻合；4 个 skipped 与基线一致。

**换行符核对**（第 4 批踩过的坑）：B 路发现 `Timeouts.java` 工作区被写成整文件 CRLF（HEAD 纯 LF），已二进制转回；A 路 5 个文件全纯 LF 无 BOM。全仓最终无 CRLF 异常。

**自检 gate**：不删改任何既有测试（B2 属"修正按错误行为固化的断言"，保留用例名并新增反向用例加严）；旧文档一律保留（历史快照段、8 份报告正文原样）；无 `rm`。

---

## 6. 五批进度

| 批次 | 主题 | 测试 |
|---|---|---|
| 1 | 挂账核实 + 路径边界 | 2526 → 2544 |
| 2 | 并发与生命周期 | 2544 → 2558 |
| 3 | 协议数据面 + P0/P1 根治可行性 | 2558 → 2560 |
| 4 | 交互层与文档口径（收官） | 2560 |
| **5** | **挂账清零 + 纪律固化** | **2560 → 2568** |

**下一步建议**：§1 两条 P0/P1 根治单独立项（需 `pom.xml` 授权 / `CREATE_SUSPENDED` 决策 / `net/` 放开），§2.1 `rawPost` 限流独立专项（先统一可复用的限流 BodyHandler 抽象），§3 的 7 个决策等齐工拍板。常规轮次里能低成本清的已基本清完。
