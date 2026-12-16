# 分期分批 Code Review · 第 22 批：`--resume` 路径解析与展示健壮性（相对路径 / 跨盘符 / 非法字符）

> 审查基线：`4d55cb8`（0.7.0，测试 2696 例）→ 本轮后 **2704 例（2700 通过 / 4 跳过）**
> 范围：新发现（`OPEN-ITEMS §2.28`）—— README/USAGE 写明 `--resume <会话ID或路径>`，
> 但传**相对路径**时必定恢复失败：`Cli.openResumedSession` 把 `Path.of(sessionIdArg)`
> 直接交给 `cwd(绝对).relativize(相对)`，抛 `IllegalArgumentException: 'other' is a
> different type of Path`；另两处同链路路径问题一并收口：跨盘符展示路径抛异常阻断恢复、
> 非法路径字符把 JDK 原始异常文案直接甩给用户。
> 当前态以 [`OPEN-ITEMS.md`](OPEN-ITEMS.md) 为准。

---

## 0. 问题与复现

旧代码（`cli/Cli.java` `openResumedSession`）：

```java
if (sessionIdArg.contains("/") || sessionIdArg.contains("\\") || sessionIdArg.endsWith(".jsonl")) {
    transcriptFile = Path.of(sessionIdArg);          // 相对路径保持相对
} else { ...按 id 前缀匹配会话... }
String displayPath = cwd.relativize(transcriptFile).toString(); // cwd 是绝对路径 → 抛 IAE
```

| 输入形态 | 旧行为 | 影响 |
|---|---|---|
| `--resume sub/session.jsonl`、`--resume session.jsonl`（相对路径） | `cwd.relativize(相对 Path)` 抛 `IllegalArgumentException: 'other' is a different type of Path`，被外层 catch 成「恢复失败: …」，退出码 1 | USAGE「会话ID或路径」写着的相对路径用法 **100% 不可用**，且错误文案是 JDK 内部 Path 类型报错，用户无从下手 |
| `--resume D:\...\session.jsonl`（从 C: 当前目录，跨盘符绝对路径） | `cwd.relativize(transcriptFile)` 抛 `IllegalArgumentException: 'other' has different root` → 恢复失败 | 恢复本可以正常读文件，却被**仅用于 stderr 展示**的相对路径计算阻断（同一 bug 的另一半） |
| `--resume bad<NUL>name.jsonl`（Windows 下还有 `* ? "` 等） | `Path.of` 抛 `InvalidPathException`，外层只打印原始 JDK 文案（`Illegal char <> at index 3`） | 用户看到的是底层异常片段，不是「无效的会话路径」这类可操作提示（退出码同为 1，不涉及落盘） |

根因：把「用户输入的路径」当成「已经定位好的文件 Path」直接用于展示计算，缺少一步
「相对路径按 cwd 解析 + 规范化」以及「展示路径无法相对化时的绝对路径回退」。

---

## 1. 改动

| 文件 | 改动 | 说明 |
|---|---|---|
| `cli/Cli.java` | 新增包内纯函数 `resolveSessionTranscript(String sessionIdArg, Path cwd)`：含分隔符或以 `.jsonl` 结尾时 `Path.of` → 相对路径 `cwd.resolve` → `toAbsolutePath().normalize()`；`InvalidPathException` 转成 `IOException("无效的会话路径: <入参> (<reason>)", e)`；否则保持原「按 id 前缀在本项目会话中匹配」逻辑，命中路径同样规范化为绝对路径；未命中仍抛 `未找到匹配的会话: <id>` | 相对路径恢复可用；所有下游 `Session.resume` / `sessionAgeDays` 拿到的都是绝对规范路径 |
| `cli/Cli.java` | 新增包内纯函数 `displaySessionPath(Path cwd, Path transcriptFile)`：两侧规范化后 `relativize`，捕获 `IllegalArgumentException`（跨盘符/不同根）退回绝对路径字符串 | 展示用的相对路径计算不再阻断恢复；同盘符输出与原口径一致 |
| `cli/Cli.java` | `openResumedSession` 改调上述两函数，删除原地的路径分支 / `cwd.relativize` | `resumeSession`（交互）与 `resumeHeadless`（`-p`）两条链路共用同一入口，自动一起修好 |
| `cli/CliNonInteractiveRunTest.java`（+2 例） | ① `resumeByRelativePathRunsHeadlesslyAndAppends`：先 `-p` 建会话，取真实转写路径相对 cwd 后的字符串作 `--resume <相对路径> -p`，断言退出码 0、stderr 含 `[恢复]`、`mainCalls==2`、原会话追加到 4 条消息；② `resumeInvalidPathReturnsOneWithReadableMessage`：入参含 NUL 的 `.jsonl`，断言退出码 1、stderr 含「无效的会话路径」、stdout 无 JSON | 端到端锚点，走真实 `Cli.run()` 全流程 |
| `cli/SessionResumePathTest.java`（新增 6 例） | 相对路径按 cwd 解析并规范化（含 `sub/../`）；纯 `.jsonl` 文件名也按 cwd 解析；绝对路径保持不变；NUL 字符转可读 `IOException`（文案含「无效的会话路径」与入参）；同根路径相对化；多根（Windows 多盘符）跨根退回绝对路径不抛异常（单根环境退回验证同根相对化） | 纯函数规则直接钉住，跨平台可跑 |

---

## 2. 先红后绿

将 `Cli.java` 临时回退到 HEAD（保留新测试编译），跑
`-Dtest=CliNonInteractiveRunTest`：

- **旧实现：Tests run: 18, Failures: 2**
  - `resumeByRelativePathRunsHeadlesslyAndAppends:436` —— `相对路径恢复应成功;err=恢复失败: 'other' is different type of Path`
  - `resumeInvalidPathReturnsOneWithReadableMessage:452` —— `应给出可读的路径错误,实际 err=恢复失败: Illegal char <> at index 3: badname.jsonl`
- **恢复本轮实现后**：`CliNonInteractiveRunTest` 18/18 绿；定向 6 类（含 `SessionResumePathTest` 6、`SingleExitDisciplineTest` 6、`CliHelpersTest` 29、`CliParseArgsTest` 23）**82/82 绿**（`-Djacoco.skip=true` 下仅覆盖率 check 如预期不满足，测试本身零失败）

---

## 3. 验证

| 项 | 结果 |
|---|---|
| 全量 `mvn -B test` | **Tests run: 2704, Failures: 0, Errors: 0, Skipped: 4** · `All coverage checks have been met` · BUILD SUCCESS |
| 基线数字 | 测试 2696→2704（+8：集成 2 + 纯函数 6）；主源 114 文件 / 30,870 行（+46）；测试文件 244→245 |
| 既有测试删除 / 弱化 | 无；`resumeUnknownIdHeadlessReturnsOne` / `resumeUnknownIdInteractiveReturnsOne` / `resumeExistingSessionRunsHeadlesslyAndAppends` / `resumeFallsBackToModelRecordedInMeta` 全部原样保留并通过 |
| 文档同步 | 本报告；`OPEN-ITEMS.md` 头部/§0/§2.28；`README.md` 状态行与导航；`docs/srs.md`；`docs/工程记录-迭代过程.md` |

---

## 4. 已知边界

- 按 id 前缀匹配仍是「本项目会话中第一个匹配项」（沿用原语义；`Session.findByPrefix` 唯一命中口径是另一入口，未在本批改选主逻辑），未引入歧义报错。
- 跨盘符恢复的真实文件场景无法在单机测试里稳定构造第二块盘上的会话文件，故跨盘符用例落在纯函数 `displaySessionPath`（多根用 `File.listRoots()` 选不同根；单根环境跳过该分支），端到端覆盖的是相对路径与非法字符两例；`displaySessionPath` 捕获 `IllegalArgumentException` 的逻辑与 Java Path 契约一致。
- `--system-prompt` 文件路径 / `--json-schema` 路径的 `Path.of` 仍可能在非法字符上抛未检查异常（`resumeSession` 外层有 `catch (Exception)`，其他入口由上层处理），不属于本批 `--resume` 范围；若后续排查启动参数健壮性可一并收口。
- OPEN-ITEMS §2.4 / §2.6（`pollPush` 阻塞等待）/ §2.8 与 §3.4~3.7 未动。

---

## 5. 交付清单

- [x] `resolveSessionTranscript`：相对路径按 cwd 解析并规范化；`InvalidPathException` → 可读 `IOException`
- [x] `displaySessionPath`：跨盘符/不同根退回绝对路径，不再阻断恢复
- [x] `openResumedSession` 共用两函数（交互恢复 + `--resume ... -p` 无头恢复同时修复）
- [x] 端到端 2 例 + 纯函数 6 例；旧实现 2 失败 → 恢复后定向 82/82、全量 2704 例绿
- [x] 报告 + `OPEN-ITEMS.md`（§0/§2.28）/ `README.md` / `docs/srs.md` / `docs/工程记录-迭代过程.md` 同步
- [x] 提交 + 推送（`git ls-remote origin refs/heads/master` 与本地 `rev-parse HEAD` 比对）