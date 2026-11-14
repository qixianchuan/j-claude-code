# 四批复审的独立复核 · 2026-11-07（R547）

>
> **【挂账状态校准 · 2026-11-14 第 4 批】** 本报告正文的「未修 / 待定 / 挂账」是**当时快照**;当前状态一律以 [OPEN-ITEMS.md](OPEN-ITEMS.md) 为准。已核实的状态变化:
> - §6 ① `Cli.java:641 /export` → **判定收口**:批次1 §4 判为有意识取舍、代码不动,豁免理由已写进 `PathBoundaryDisciplineTest`
> - §6 ② A 批 P2-8(Hooks 外层注入)、③ P2-10(WebSearch SSRF) → **仍未修**,见 OPEN-ITEMS §2.7 / §3.6
>
> 旧正文原样保留,不作当前态使用。

> **谁做的**：外部复审人（我），**不采信 `code-review-2026-11-01-分期复审.md` 作者的自述结论**。
> **基线**：`8e8a6d7`（R546 收尾后）。`./mvnw -B clean verify` → **2512 / 0 失败 / 0 错误 / 3 跳过**，BUILD SUCCESS，覆盖率门禁通过。
> **方法**：不看作者怎么说，只做三件事 —— ① 修复代码是否真的堵住了它声称堵的东西；
> ② 纪律测试是否只是假保护；③ 同类根因在其他地方是否还有漏网。
> 每条结论都附 `文件:行` 或可复现探针输出。

---

## 0. 结论速览

| 维度 | 结论 |
|---|---|
| 修复质量 | **高**。抽查的 A 批 P0-1、C 批 P0-1、D 批 P1-4 修复代码都真的堵住了原缺陷，不是加注释了事 |
| 纪律测试 | **不是假保护**。注入违规后 `SingleExitDisciplineTest` 精确报出 `BashTool.java:94`（见 §2） |
| 挂账台账 | **诚实**。自述"未修"的确实没修（`Hooks` 未改注入、`WebSearch` 仍 `followRedirects(NORMAL)`、`JCC_TRUST_PROJECT_HOOKS` 未改名） |
| **本轮新发现** | **2 处四批均遗漏的真缺陷**（§3、§4）+ 1 处"有意识取舍但未告知用户"（§5） |
| 作者的一处自我论证 | **值得肯定**：`matchRule` 的大小写取舍是有意识的安全权衡，不是疏忽（§5.1） |

**总评**：四批复审质量在同类项目中属上乘——它自己抓出了 P0，还自己识破了一条自己写的假保护用例
（R546 §7.3）。但"路径归一化"这条主线**只修到"同一文件的不同写法"，没修到"同一文件的真实身份"**，
于是留下两处同类漏网。

---

## 1. 抽查的修复是否真的有效

### 1.1 A 批 P0-1（deny 归一化）—— 有效

`PermissionGate.ruleTargets` 对 6 个路径类工具展开"同一资源的全部写法"（原字面 + 归一化绝对 +
相对 cwd + `./` 前缀），deny/allow 两侧对称应用。

探针实测（`deny=["Read(./.env)"]`，真实文件 + 真实 `PermissionGate` 公开 API）：

| 模型传入 | 裁决 | 正确？ |
|---|---|---|
| `./.env` | DENIED | ✅ |
| `.env` | DENIED | ✅ |
| `././.env` | DENIED | ✅ |
| `sub/../.env` | DENIED | ✅ |
| `<绝对路径>/.env` | DENIED | ✅ |

`PermissionGateTest:133` / `:146` 两条用例确实是整表断言，不是单点。**这个 P0 修干净了。**

### 1.2 C 批 P0-1（thinking signature）—— 有效

`AnthropicProvider:674` 的 `signature_delta` 分支真的接上了 `StringBuilder`，`:700` 组装时回填。
`AnthropicThinkingSignatureTest` 用的是**真 SSE 夹具**（`:47` 起逐帧构造），不是 mock 掉解析层。
与 `e305787` 那个"协议字面量在测试里 0 命中"的教训相比，这次的做法是对的。

### 1.3 D 批 P1-4（`@` 展开越界）—— 部分有效，见 §4

`AtMention.resolveSafely:195-202` 加了 `startsWith(root)` 判定，堵住了 `@../../.ssh/id_rsa`。
**但它用的是词法比较，没解链接** —— 详见 §4。

---

## 2. 纪律测试不是假保护（实测）

R546 自己记录过一次"我写的用例是假保护"（§7.3），所以这条最该怀疑。做法：往**非白名单**文件注入违规，看它是否变红。

| 注入位置 | 注入内容 | 结果 |
|---|---|---|
| `PathSafety.java`（白名单内） | `target.getFileName() + ".tmp"` | `Tests run: 6, Failures: 0` —— 按设计不扫自己，**符合预期** |
| `BashTool.java`（白名单外） | `String bad = "x" + ".tmp";` | **`Failures: 1`**，报 `tool\BashTool.java:94` ✅ |

另核实它的三条自保措施都是真的（不是摆设）：

- `loadSources` 有 fail-fast：扫到 0 个文件或 `<50` 个文件即失败，防"路径错了导致全员零命中"；
- `scannerActuallyReadsCode` 断言能扫到 `class ` 与 `TruncateService.safeCut` —— 防扫描器本身失效；
- `displayTruncationRuleIsNeitherTooWideNorTooNarrow` 对谓词做**正反两向**自测（正例不报、反例必报）。

**结论：这条纪律测试可以长期留在 CI 上。** 局限也已在类注释里如实写明（行尾注释不算违规、不跨行识别）。

---

## 3. 【新发现 · P1】`Session` 校验点的目录边界用词法 `startsWith`，junction 可越界

| 项 | 内容 |
|---|---|
| 位置 | `tool/Checkpoints.java:374` |
| 现状 | `if (!resolved.startsWith(base)) throw ...` |
| 问题 | `startsWith` 是**词法**比较，不解析链接。cwd 内一个 junction 指向区外目录时，判定为"在界内" |
| 对照 | `PathSafety.isInside:66-82` 已经是**正确实现**（沿路径找最近已存在祖先做 `toRealPath` 再比）。同仓两套口径 |
| 严重度 | **P1** —— 检查点 blob 是 `restore` 的数据来源，越界读区外文件 |

**为什么四批都没发现**：A 批把"路径归一化"当成 `PermissionGate` 的**规则匹配**问题在修，
没有把它当成**全仓不变量**（"凡是判 '在不在 cwd 内' 的地方都必须走 `PathSafety.isInside`"）来扫。
这正是 B 批 §3.5 那句"台账记了 ≠ 代码做了"的镜像形态：**教训记了，但没扩散成机制。**

**全仓同族盘点**（`grep -rn "startsWith(root)\|startsWith(cwd\|startsWith(base)"`）：

| 位置 | 判定对象 | 是否真缺陷 |
|---|---|---|
| `PathSafety.java:85` | 兜底分支（祖先不存在时） | 否 —— 已在 `isInside` 内部，且是"无祖先"的退化路径 |
| `PermissionGate.java:999` | 生成 `ruleTargets` 的相对写法 | 否 —— 只用于**扩展候选写法**，真正的裁决仍走 `isInside` 语义 |
| `AtMention.java:197` | `@` 展开的边界 | **是**，见 §4 |
| `Checkpoints.java:374` | 检查点 blob 边界 | **是**，见本条 |
| `Cli.java:641` | `/export` 输出路径 | 存疑 —— 见 §6 待定项 |
| `ProjectContext.java:92` | 子目录约定注入的边界 | 否 —— 越界只是"不多注入一段提示词"，无泄露；且下一步 `getParent()` 循环以 `equals(root)` 收口 |

---

## 4. 【新发现 · P1】`@` 展开修了 `../` 却没修链接 —— 与 R521 同一形态

`AtMention.resolveSafely:195-202` 加了 `startsWith(root)`，堵住了 `@../../.ssh/id_rsa`。
但 `p.startsWith(root)` 是词法判定，**junction/symlink 能直接穿过去**。

实测探针（cwd 内建 junction 指向区外目录，`mklink /J` 不需管理员权限）：

```
junction 建立: true
raw = link/id_rsa
  normalize 后      : <cwd>\link\id_rsa
  startsWith(root)  : true          <- @ 展开据此放行
  toRealPath        : <outside>\id_rsa
  真实路径在 root 内? false         <- 实际是区外文件
  能读到内容吗       : PRIVATE-KEY-OUTSIDE
```

**后果链**：项目 `.jclaudecode/commands/foo.md` 里写 `@link/id_rsa`（`link` 是仓库自带的 junction）
→ 用户敲 `/foo` → 区外私钥在**无权限提示、无信任门、无告警**下进入请求体。这与 D 批 P1-4 描述的
后果完全一致，只是绕的形态从 `../` 换成了链接。

**R521 已经踩过同一个坑**（`docs/notes/430`：junction 让 `isSymbolicLink` 失效、`Files.walk` 下钻）。
当时的修法是 `PathSafety.subtreeContainmentFilter`，**但没把 `isInside` 推广到所有边界判定点**。

**修法（现成，不新增抽象）**：`AtMention` 与 `Checkpoints` 都改调 `PathSafety.isInside(cwd, p)`。
`cli → tool` 已有 27 处依赖（`Cli` 就 import 了 15 个 tool 类），加这一处不引入新耦合。

---

## 5. 一处"有意识取舍"，但我认为代价没向用户说明

### 5.1 `matchRule` 对路径大小写敏感 —— 取舍本身是对的

`PermissionGate:1096` 的注释明确论证：

> 非 Bash 工具（Read/Edit/…）的值是文件路径，**在 Linux 上大小写有语义**，
> 误放开路径规则比让规则失效更危险 → 保持敏感。

这条推理站得住：若改成大小写不敏感，Linux 上 `deny=["Read(src/Config.java)"]` 会误伤 `src/config.java`，
**扩大 deny 覆盖面**——比规则失效更糟的方向。**判它有意识、不是缺陷。**

### 5.2 但代价在 Windows 上是实打实的，且用户看不到

探针实测（`deny=["Read(./.env)"]`，cwd 内有真实 `.env`）：

| 传入 | 裁决 | 文件实际存在？ |
|---|---|---|
| `./.env` | DENIED | 是 |
| `.env` | DENIED | 是 |
| `.ENV` | **ALLOWED** | **是（同一份 `SECRET=1`）** |
| `.Env` | **ALLOWED** | **是** |

即：Windows/macOS（默认大小写不敏感的文件系统）上，`deny` 可以被**只改大小写**绕过，而
`.env` 恰恰是 `PermissionGate:157-160` 自列的敏感凭证文件、`ReadTool` 除 cwd 边界外无 `.env` 特判
——deny 是唯一防线。

**定性**：P2，不是 P1。理由：① 这不是"规则没生效"，是"规则按文档语义生效了但平台语义不同"；
② 作者已论证反向改法的风险更大；③ 攻击方需要**知道**能被绕（模型很容易试出来，但这是提示注入下的
概率问题，不是必然）。

**真正该修的是"用户不知道"**：`docs/USAGE.md` 与 README 的"已知限制"都没提这一条。
用户照着官方示例写 `deny=["Read(./.env)"]` 会以为 `.env` 已被保护。

**建议（二选一，都小）**：
1. **文档**：`README` 已知限制 + `USAGE.md` 权限章节加一行"路径规则按字面大小写匹配；Windows/macOS
   上同一文件的其他大小写写法不会被 deny 覆盖，请写 `deny=["Read(*.env)"]` 这类前缀形态"；
2. **机制**：仅当 `os.name` 表明文件系统不敏感时，让 `PATH_RULE_TOOLS` 走 `equalsIgnoreCase`
   （即把 5.1 的取舍按平台分化）——代价是 Windows 上会略微扩大 deny 面，方向上仍偏保守。

我倾向 **1**（零风险，且先把"我们知道自己有这个边界"告知用户）；2 留作后续。

---

## 6. 待定，需作者判断（我不擅改）

| 位置 | 疑问 | 为什么我不下结论 |
|---|---|---|
| `Cli.java:641`（`/export`） | 同样是词法 `startsWith`，junction 可越界写 | `/export` 是**用户显式发起**的归档动作、目标路径来自用户输入（不是模型），威胁模型不同。是否值得为它加 `isInside` 属权衡，不是安全缺口的判定问题 |
| A 批 P2-8（`Hooks` 改注入） | 仍挂账，`AgentLoop:412` 每次 `Hooks.load` | 改构造器会动所有调用点，作者已说明"单独一轮"。我认同不该在本轮顺手做 |
| A 批 P2-10（`WebSearch` SSRF） | 仍 `followRedirects(NORMAL)` | 作者已论证"不是模型可用的绕过"（主机来自环境变量、query 已 URL 编码）。我复核该论证成立 |

---

## 7. 给作者的三条建议（按性价比排序）

1. **把 `isInside` 变成全仓不变量**，不是某处的实现细节。加一条纪律测试：
   `src/main` 里出现 `startsWith(` 且同行含 `root|cwd|base` 的，必须走 `PathSafety.isInside`
   —— 与既有 `SingleExitDisciplineTest` 同款做法（它已证明这类扫描真能拦住人）。
   这一条能同时覆盖 §3、§4，并防住第三处。
2. **文档补 §5.2**（零风险，一句话）。
3. `Cli.java:641` 的 `/export` 按你自己对威胁模型的判断决定是否收口。

---

## 8. 复核结论

- 四批复审**不是走过场**：P0 修得实、挂账记得诚、纪律测试真能拦人；
- 但"路径边界"这条主线**只到"写法归一化"，没到"身份归一化"**，留下 §3、§4 两处；
- 两处修法都是**复用现成的 `PathSafety.isInside`**，不新增抽象；
- 建议 1（把 `isInside` 升级为带纪律测试的不变量）比修这两处更有价值 —— 它防的是第三处。

---

## 9. 本轮已落地（R547）

复核当晚按 §7 建议 1、2 做了处置，**生产代码两处、纪律测试一条、文档一处**。

### 9.1 两处 P1 已修（复用 `PathSafety.isInside`，不新增抽象）

| 位置 | 改动 |
|---|---|
| `cli/AtMention.java` | `resolveSafely` 的 `p.startsWith(root)` → `PathSafety.isInside(cwd, p)`。方法注释保留 R544 的原委并追加 R547 的实测证据 |
| `tool/Checkpoints.java` | manifest blob 边界同样的词法比较 → `PathSafety.isInside(base, resolved)` |

**端到端反证**（junction 探针，`mklink /J` 指向区外后读 `id_rsa`）：

```
junction: true
修复前(词法 startsWith) : true     <- 放行(越界)
修复后(PathSafety.isInside): false  <- 拒绝
验证:isInside 对区内文件仍放行 = true   (无误伤)
验证:isInside 对 ../ 越界仍拒绝   = false (原能力保留)
```

### 9.2 纪律测试：`PathBoundaryDisciplineTest`（本轮真正的产出）

按 `SingleExitDisciplineTest` 的成法，把"边界判定必须走 `isInside`"钉成可执行断言。
扫描 `src/main` 的 `.startsWith(` 且同行含 `root/cwd/base` 的行 —— 即"判是否在某根之内"。

**首次运行抓出 5 处**，逐个判性质后 3 处豁免、2 处（即 §9.1）修掉：

| 命中 | 性质 |
|---|---|
| `tool/PathSafety.java:85` | 豁免：`isInside` 自身的"无已存在祖先"退化分支，此时无可 realpath |
| `tool/PathSafety.java:88` | 豁免：正常分支，两个操作数**都已 `toRealPath`**，词法比较作用在真实路径上 —— 正是本规则要求的做法 |
| `tool/PermissionGate.java:999` | 豁免：只用于**扩展候选写法**供规则匹配，真裁决仍走 `isInside` |
| `cli/ProjectContext.java:92` | 豁免：越界最坏后果是"少注入一段提示词"，且下一步以 `equals(root)` 收口 |
| `cli/Cli.java:641` | 豁免：`/export` 目标来自**用户输入**、非模型，威胁模型不同（见 §6）；注释写明"若将来支持模型构造路径必须改回" |
| **`cli/AtMention.java`** | **真缺陷 → 已修** |
| **`tool/Checkpoints.java`** | **真缺陷 → 已修** |

**变异验证**（把 `AtMention` 退回词法形态，重造 R544 那个洞）：

```
Tests run: 2, Failures: 1
命中: [cli/AtMention.java:204-startsWith]   <- 精确指向,不是笼统红
```

**豁免机制的防退化设计**：豁免登记的是"文件:行"而不是文件名，行号一动就必须重新审一次 ——
避免像 `EXIT_FILES` 那样慢慢变成免检名单。每条豁免都附"为什么这里词法无害"的论证。

**局限**（与既有纪律测试同款，宁窄勿宽）：按行判定、注释行跳过、不跨行识别。

### 9.3 文档补了 §5.2（零风险）

`README.md` 已知限制表新增一行：路径规则按字面大小写匹配，Windows/macOS 上
`deny=["Read(./.env)"]` 拦不住 `.ENV`，并给出可用写法（前缀形态 `Read(*.env)`）。
同时说明**为什么不改成不敏感**（Linux 上会误伤 `Config.java` vs `config.java`，扩大 deny 面更糟）。

### 9.4 验证

```
./mvnw -B clean verify
[WARNING] Tests run: 2514, Failures: 0, Errors: 0, Skipped: 3
[INFO] All coverage checks have been met.
[INFO] BUILD SUCCESS
```

2512 → **2514**（+2：边界纪律扫描的"扫描器自检" + "未豁免词法判定为零"）。

### 9.5 仍留给作者拍板

| 项 | 我的建议 |
|---|---|
| §6 `Cli.java:641` `/export` 是否收口 | 已豁免并写明条件；等作者判威胁模型 |
| §5.2 是否按平台分化大小写 | 我选文档而非改机制；若作者要改，只在 `os.name` 表明不敏感时才 `equalsIgnoreCase` |
| A 批 P2-8 / P2-10 | 认同作者"单独一轮"的判断，不动 |
