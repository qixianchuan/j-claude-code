# 分期分批 Code Review · 第 15 批：`InputHistory` 无上限 / 整读 / 不净化 / 权限收口（OPEN-ITEMS §2.24）

> 审查基线：`e8168bb`（0.7.0，测试 2670 例）→ 本轮后 **2676 例（2672 通过 / 4 跳过）**
> 范围：`cli/InputHistory.java`（`~/.jcc/history`）—— 09-13 报告 P2 `2.37`（umask 权限 + 永不轮转）与
> 11-01 复审 §5.5「`InputHistory` 无上限」两处长期挂账（此前漏记在 OPEN-ITEMS 里，本轮补登 §2.24 并收口）。
> 结论：`append` 超软上限轮转到 `history.1`、POSIX 0600；`recent` 流式读只留尾 n 条；`append`/`recent`
> 净化 ANSI/控制字符。新增 `InputHistoryGuardTest` 6 例（**先红后绿**：旧实现 12 例中 4 失败）。
> 当前态以 [`OPEN-ITEMS.md`](OPEN-ITEMS.md) 为准。

---

## 0. 怎么发现的

第 14 批收口子进程输出后，复查「11-01 分期复审 §5.5 未修（入挂账）」清单，发现两条描述的是同一个类：

- 09-13 报告 `2.37`：`cli/InputHistory.java:43-54` —— 「历史按 umask 默认权限追加（可能含粘贴的密钥），且永不轮转」
- 11-01 复审 §5.5：「`InputHistory` 无上限」（以及工程记录 R547 计划里也写过「`InputHistory` 无上限」）
- 但 `OPEN-ITEMS.md` 里查不到对应条目（挂账链条在这两轮之间断掉）—— 本轮既补登 §2.24 又修复。

核对现行 `InputHistory.java`（74 行）：

| 缺陷点 | 旧实现 | 后果 |
|---|---|---|
| 永不轮转 | `Files.writeString(..., CREATE, APPEND)` 无限追加 | `~/.jcc/history` 随使用线性增长、无上限 |
| 回看整读整文件 | `recent(n)` 用 `Files.readAllLines(file)` 全量物化 → `subList` 取尾 | 文件越大每次 `/history` 内存/耗时越高 |
| 不净化 | `append` 原样落盘、`recent` 原样返回；REPL `/history` 直接 `out.println`（TUI `clip` 也只换 `\n`/`\r`） | 粘贴进含 ESC/ANSI/控制字符的输入原样落盘，回看时打到终端可注入控制序列；多行粘贴被拆成多条历史 |
| 权限 | 按进程 umask 建文件（POSIX 常见 0644） | 历史可能含粘贴的密钥/token，同机其他用户可读 |

---

## 1. 改动（1 个生产文件 + 1 个测试文件）

| 文件 | 改动 | 说明 |
|---|---|---|
| `cli/InputHistory.java` | ① `append` 前若文件超过软上限 `DEFAULT_MAX_HISTORY_BYTES = 512 KiB`（系统属性 `jcc.history.maxBytes` 可覆盖，非法/非正回退默认），改名为 `history.1`（`REPLACE_EXISTING`，只保留一代；失败不丢历史、继续追加，与 `PermissionGate.rotateAuditIfNeeded` 同口径）。② `recent(n)` 改 `Files.newBufferedReader` 流式逐行 + `ArrayDeque` 只保留末尾 n 条（初值 `min(max(n,1),256)` 防大 n 预分配）。③ 新增 `sanitize(line)`：先 `Tui.stripAnsi`（复用单一出口）剥 CSI 序列，再把其余 ISO 控制字符（ESC/换行/制表/BEL 等）折叠为单个空格并 `strip()`；`append` 落盘前与 `recent` 读出时都过它（旧历史文件也净化）。④ `ensureOwnerOnlyQuietly`：POSIX 上首次创建即以 `rw-------`（`createFile` + `PosixFilePermissions.asFileAttribute`，无先 0644 再 chmod 的窗口）并对已存在文件收紧到 0600；非 POSIX 平台（Windows）捕获 `UnsupportedOperationException` 静默跳过。⑤ `append`/`recent` 加 `synchronized`。 | 正常单行中文/ASCII 输入逐字不变（`InputHistoryTest` 6 例全绿）；`history.1` 只保留一代 → 磁盘占用上限 ≈ 2×阈值；`maxHistoryBytes()` 每次读取系统属性（与 `BoundedBodyHandlers.maxBytes()` 同口径，可测试注入）。失败仍 fail-soft 不阻断主流程 |
| `test/.../cli/InputHistoryGuardTest.java`（新，6 例） | ① 注入 `jcc.history.maxBytes=100` 写 45 条 → `history.1` 存在、当前文件 ≤100+16 字节、`recent(3)` 为末 3 条、档案为较早历史且不含最新条；② 默认 512KiB 阈值：预置 600KB 历史再 `append("fresh")` → 轮转且当前只剩 `fresh`；③ 5000 行文件 `recent(20)` 与整读语义一致；④ 旧文件含 `ESC[31m…ESC[0m`/BEL/`\r\n` → 读回剥色码、控制符折叠为空格、无任何 ISO 控制字符；⑤ `append("a\\x1b[31mb\\x07c\\nd")` → 落盘无 ESC/BEL、单行、`recent` 为 `["ab c d"]`；⑥ POSIX 权限：`append` 后权限为 `rw-------`（Windows 无 POSIX 视图则只验证无异常，不增加 skip 计数） | 测试只用既有公开 API + 字面量系统属性键（不引用新增包私有常量），保证回退生产文件时仍可编译并确定性转红 |

---

## 2. 先红后绿

把 `cli/InputHistory.java` 临时改回 HEAD（`e8168bb`）版本，跑 `InputHistoryGuardTest,InputHistoryTest`（`-Djacoco.skip=true`）：

- **旧实现：Tests run: 12, Failures: 4**
  - `historyRotatesWhenExceedingMaxBytes`（`history.1` 不存在）
  - `defaultThresholdRotatesAtHalfMiB`（默认阈值不轮转）
  - `recentSanitizesLegacyFileWithEscapesAndControls`（旧实现读回含 ESC/BEL，期望 `beforered after` 实得 `beforeredafter`）
  - `appendSanitizesBeforeWritingAndFlattensControlChars`（旧实现落盘含 ESC 序列且拆成两行）
  - （`recentReadsLargeHistoryTailOnly` 与 POSIX 权限用例在 Windows 旧实现下通过 —— 前者是语义回归守卫，后者需 POSIX 才转红）
- **恢复本轮实现后：Tests run: 6 + 6 = 12, Failures: 0**；随后 `CommandParityTest` 7 + `BranchNoticeIntegrationTest` 22 一并定向全绿（41/41）

---

## 3. 验证

| 项 | 结果 |
|---|---|
| 定向（4 类 41 例） | `InputHistoryGuardTest` 6 + `InputHistoryTest` 6 + `CommandParityTest` 7 + `BranchNoticeIntegrationTest` 22 —— 全绿 |
| 先红后绿 | 旧实现 12 例中 4 失败；恢复后 12/12 绿 |
| 全量 `mvn -B test`（PATH 含 git） | **Tests run: 2676, Failures: 0, Errors: 0, Skipped: 4** · BUILD SUCCESS · JaCoCo 门禁通过 |
| 既有测试删除 / 弱化 | 0 行删除（新增 1 个测试文件） |
| 文档同步 | 本报告；`OPEN-ITEMS.md` 头部 + §0 + §2.24 + §4；`README.md`；`docs/srs.md`；`docs/工程记录-迭代过程.md` |

---

## 4. 确认健康 / 不改

- `InputHistory.disabled()` 零操作语义不变；`recent(n<=0)` 返回空；文件不存在/读失败返回空列表（fail-soft）
- `CommandParityTest`（REPL/TUI `/history` 输出一致性）与 `BranchNoticeIntegrationTest`（TUI 任务输入经 `InputHistory` 落盘、跨会话连续、`/history` 空提示）全绿
- `recent` 读取出错（如非法 UTF-8）仍返回空列表，与旧 `readAllLines` 的 catch 口径一致
- `history.1` 只保留一代（多次轮转 `REPLACE_EXISTING` 覆盖旧档案），与审计轮转 `audit.jsonl.1` 同款；未做压缩归档（历史体积小，不需要）
- 未改 `Cli` / `Fullscreen` 的 `/history` 渲染（净化已下沉到 `InputHistory.recent` 单一出口）；未改 `PermissionGate` 审计轮转
- 未新增环境变量（系统属性 `jcc.history.maxBytes` 不进 `EnvVarDocDisciplineTest` 清单，与 `jcc.audit.maxBytes` / `jcc.http.max.response.bytes` 同口径）
- OPEN-ITEMS §1.1 / §2.4 / §2.6 / §2.8 / §3 未动

---

## 5. 交付清单

- [x] `InputHistory.append`：软上限轮转 `history.1` + POSIX 0600 + 落盘前净化
- [x] `InputHistory.recent`：流式读尾部 n 条 + 读时净化（旧历史文件也安全）
- [x] `InputHistoryGuardTest` 6 例（旧实现 4 失败 → 恢复后全绿）
- [x] 全量回归 2676 例（2672 通过 / 4 跳过），JaCoCo 门禁通过
- [x] `OPEN-ITEMS.md`（§0 基线 / 补登并收口 §2.24 / §4）、`README.md`、`docs/srs.md`、`docs/工程记录-迭代过程.md`
- [x] 提交 + 推送（`git ls-remote origin refs/heads/master` 与本地 `rev-parse HEAD` 比对）

**遗留（如实记录）**：`history.1` 归档不做清理（只留一代，磁盘上限 ≈ 2×阈值）；`jcc.history.maxBytes` 仅系统属性
（与同族轮转接缝一致，不引入新环境变量）；多行输入在历史里被折叠成一行（一次输入一条记录），与旧行为
（按换行拆成多条）不同，属有意的净化取舍。OPEN-ITEMS §3 待拍板项未动。