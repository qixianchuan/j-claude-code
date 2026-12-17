# 分期分批 Code Review · 第 24 批：CLI 路径参数非法字符健壮性（`--system-prompt` / `--json-schema` / `/export`）

> 审查基线：`66bae70`（0.7.0，测试 2704 例）→ 本轮后 **2709 例（2705 通过 / 4 跳过）**
> 范围：新发现（`OPEN-ITEMS §2.29`，也即第 22 批报告 §4「已知边界」点名的剩余路径参数）——
> 三处在遇到非法路径字符（NUL、Windows `* ? "` 等 `InvalidPathException`）时把**未检查异常**
> 直接抛给调用方：`--system-prompt` 启动崩溃、`--json-schema` 绕过「退出码 2 + 可读报错」口径、
> `/export` 打断交互循环（REPL/TUI 只 catch `IOException`）。当前态以
> [`OPEN-ITEMS.md`](OPEN-ITEMS.md) 为准。

---

## 0. 问题与复现

| 入口 | 旧实现 | 后果 |
|---|---|---|
| `--system-prompt <路径>` | `assembledSystemPrompt` 直接 `Path.of(overrideFile)`，无 catch；`Cli.run` 在 324 行调用处也无 catch | 非法路径字符抛 `InvalidPathException` 冒泡出 `run()`：启动直接异常退出，而不是按既有口径「告警并退回默认系统提示词」 |
| `--json-schema <路径/内联>` | `JsonSchemaGuard.readSchema` 直接 `Path.of(s)`；`Cli.run` 只 `catch (IOException)` 返回 2 | `InvalidPathException` 是 RuntimeException，绕过 catch → 进程异常退出，不是参数错误退出码 2，也没有可读文案 |
| `/export <文件名>` | `exportMarkdown` 直接 `Path.of(name)` + `cwdAbs.resolve(name)`；REPL `catch(IOException)`、TUI `catch(java.io.IOException)` | 非法文件名抛未检查异常，打断 REPL 循环 / TUI tick（越界路径另当别论，已有 §3.4 决策） |

三者同属「用户输入路径 → `Path.of` 未兜住 `InvalidPathException`」，与第 22 批 `--resume` 同族。

---

## 1. 改动

| 文件 | 改动 | 说明 |
|---|---|---|
| `cli/Cli.java` `assembledSystemPrompt` | `Path.of(overrideFile)` 包 `try/catch (InvalidPathException)`，打印 `[警告] --system-prompt 路径无效,退回默认系统提示词: <入参> (<reason>)`，`override` 保持 `null` 走默认提示词；文件缺失/读取失败两条既有分支文案不变 | 启动不再被非法路径打断；与「文件缺失→警告退回默认」同口径 |
| `cli/Cli.java` `exportMarkdown` | 把 `Path.of(name)`、`isAbsolute` 判定、`cwdAbs.resolve(requested).normalize()` 包进 `try/catch (InvalidPathException)` → `IOException("导出路径无效: <name> (<reason>)", e)`；越界判断改到 resolve 后用独立 `if (!target.startsWith(cwdAbs))` 抛原 `IOException("导出路径必须位于项目目录内,拒绝越界: ...")` | 非法字符 → REPL/TUI 展示「导出失败: 导出路径无效…」；越界/绝对路径拒绝语义与文案逐字不变；`PathBoundaryDisciplineTest` 的 `/export` 豁免键随代码行同步（词法判定保留，§3.4 决策未变） |
| `cli/JsonSchemaGuard.java` `readSchema` | `Path.of(s)` 包 `try/catch (InvalidPathException)` → `IOException("无效的 JSON Schema 路径: <s> (<reason>)", e)` | 调用方既有 `catch (IOException)` 收口为退出码 2 + 可读 stderr |
| `CliHelpersTest.java`（+2 例） | `exportInvalidFileNameThrowsReadableIOException`：NUL 文件名断言 `IOException` 且文案含「导出路径无效」与入参；`assembledSystemPromptFallsBackOnInvalidOverridePath`：NUL override 路径结果与 `null` override 完全一致 | 纯函数锚点 |
| `JsonSchemaGuardTest.java`（+1 例） | `invalidSchemaPathFailsAsReadableIOException`：NUL 路径断言 `IOException` 且文案含「无效的 JSON Schema 路径」 | 纯函数锚点 |
| `CliNonInteractiveRunTest.java`（+2 例） | `invalidSystemPromptPathWarnsAndContinues`：`--system-prompt bad\0override.txt -p 你好` 断言退出码 0、stderr 含「--system-prompt 路径无效」、主调用 1 次；`invalidJsonSchemaPathReturnsTwoWithReadableMessage`：`--json-schema bad\0schema.json` 断言退出码 2、stderr 含「无效的 JSON Schema 路径」、stdout 空 | 端到端走真实 `Cli.run()` |
| `PathBoundaryDisciplineTest.java` | `EXEMPT` 中 `/export` 项键从 `if (Path.of(name).isAbsolute() \|\| !target.startsWith(cwdAbs)) {` 更新为新行 `if (!target.startsWith(cwdAbs)) {` | 纪律规则要求「代码行变了要重审」；此处仍是同一处用户输入路径的已决定词法判定（§3.4），豁免理由不变，测试规则未放宽 |

---

## 2. 先红后绿

将 `Cli.java`、`JsonSchemaGuard.java` 临时回退到 HEAD（保留新测试），跑
`-Dtest=CliHelpersTest,JsonSchemaGuardTest,CliNonInteractiveRunTest`：

- **旧实现：Tests run: 66, Failures: 2, Errors: 3**
  - `CliHelpersTest.exportInvalidFileNameThrowsReadableIOException:120` —— 期望 `IOException`，实抛 `InvalidPathException`
  - `CliHelpersTest.assembledSystemPromptFallsBackOnInvalidOverridePath:194` —— `InvalidPath: Illegal char <>`
  - `JsonSchemaGuardTest.invalidSchemaPathFailsAsReadableIOException:50` —— 期望 `IOException`，实抛 `InvalidPathException`
  - `CliNonInteractiveRunTest.invalidSystemPromptPathWarnsAndContinues:463` —— `runCli` 内抛 `InvalidPath`
  - `CliNonInteractiveRunTest.invalidJsonSchemaPathReturnsTwoWithReadableMessage:475` —— 同上
- **恢复本轮实现后**：全量 **2709 例（2705 通过 / 4 跳过）**、JaCoCo 门禁通过、BUILD SUCCESS。
- 首轮全量曾因 `PathBoundaryDisciplineTest.noUnguardedLexicalBoundaryCheck` 报 1 失败（豁免键仍是旧代码行），同步键后全绿；属于规则「实现变了要重审」的预期命中，未改规则。

---

## 3. 验证

| 项 | 结果 |
|---|---|
| 全量 `mvn -B test` | **Tests run: 2709, Failures: 0, Errors: 0, Skipped: 4** · `All coverage checks have been met` · BUILD SUCCESS |
| 基线数字 | 测试 2704→2709（+5）；主源 114 文件 / 30,904 行；测试 245 文件 |
| 既有测试删除 / 弱化 | 无；`exportRejectsTraversalOutsideCwd`（越界/绝对路径拒绝）、`missingSchemaFileFailsLoudly`、`assembledSystemPromptWarnsAndFallsBackOnMissingFile` 全部原样保留并通过 |
| 文档同步 | 本报告；`OPEN-ITEMS.md` 头部/§0/§2.29；`README.md` 状态行与导航；`docs/srs.md`；`docs/工程记录-迭代过程.md` |

---

## 4. 已知边界

- `/export` 的词法越界判定仍按 §3.4 的已定取舍保留（用户输入、非模型构造路径），本批只处理非法字符异常类型，未改越界语义。
- `--system-prompt` 文件内容仍无大小上限（整读用于系统提示词，需要完整内容）；属于设计内全文读取，不在本批。
- 其他 `Path.of` 调用点已排查（`cli` 包仅剩启动 cwd、`exportMarkdown` 已兜、`resolveSessionTranscript` 第 22 批已兜、`JsonSchemaGuard` 本批已兜），无同族遗漏。
- `OPEN-ITEMS §3.7` 发布治理（LICENSE 选型 / 0.7 发布物 / CI 引擎验证）仍为唯一需 owner 决定事项，未动。

---

## 5. 交付清单

- [x] `--system-prompt` 非法路径 → 告警退回默认，不崩溃
- [x] `--json-schema` 非法路径 → `IOException` → 退出码 2 + 可读报错
- [x] `/export` 非法文件名 → `IOException` → REPL/TUI 展示「导出失败: 导出路径无效…」
- [x] 5 例新测试；旧实现 2 失败 + 3 错误 → 恢复后全量 2709 例绿；`PathBoundaryDisciplineTest` 豁免键按新代码行同步
- [x] 报告 + `OPEN-ITEMS.md`（§0/§2.29）/ `README.md` / `docs/srs.md` / `docs/工程记录-迭代过程.md` 同步
- [x] 提交 + 推送（`git ls-remote origin refs/heads/master` 与本地 `rev-parse HEAD` 比对）