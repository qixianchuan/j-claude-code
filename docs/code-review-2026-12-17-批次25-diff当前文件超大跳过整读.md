# 分期分批 Code Review · 第 25 批：`/diff` 当前文件超大跳过整读

> 审查基线：`ed1717e`（0.7.0，测试 2709 例）→ 本轮后 **2710 例（2706 通过 / 4 跳过）**
> 范围：新发现（`OPEN-ITEMS §2.30`）—— `ChangeDiff.changes` 对基线快照有
> `Checkpoints.MAX_BLOB_BYTES`（10MB）约束，但读取「当前文件」一侧没有任何大小上界：
> 会话期间外部程序把文件改到 GB 级后，`/diff`（以及 TUI `/diff` 的 summary）会先整读进堆、
> 再谈行级对照，直接 OOM。当前态以 [`OPEN-ITEMS.md`](OPEN-ITEMS.md) 为准。

---

## 0. 问题

`tool/ChangeDiff.java`（批次 25 前）：

```java
oldText = Files.readString(b.snapshotFile(), StandardCharsets.UTF_8);
newText = Files.exists(current)
        ? Files.readString(current, StandardCharsets.UTF_8)   // 无大小检查
        : null;
```

- 基线快照侧：`Checkpoints` 单文件超过 `MAX_BLOB_BYTES`（10MB）不进快照，快照天然有界。
- 当前文件侧：`Checkpoints.record` 之后，文件可能被外部构建/日志/工具改写增长到任意大（不受本仓写工具约束，也不受检查点快照上限约束）。`Files.readString` 会把整个文件读成 String（JDK 内部 byte[] + String 双份内存），几 GB 文件会在 `/diff` 里直接 OOM；即使不 OOM，行级 split + 对照也可能白耗大量 CPU/内存，而最终输出本就截断在 `MAX_OUTPUT_LINES = 400`。
- 与第 21 批（文本前缀有界读取）、第 24 批（CLI 路径参数）同族：展示/预览路径必须受有界约束。

---

## 1. 改动

| 文件 | 改动 | 说明 |
|---|---|---|
| `tool/ChangeDiff.java` `changes` | 读当前文件前检查 `Files.size(current) > Checkpoints.MAX_BLOB_BYTES`，超限直接 `FileChange(path, 0, 0, null, "(当前文件超过 10MB,跳过行对照)")` 并 `continue`；不再整读当前文件 | 与快照侧 `MAX_BLOB_BYTES` 同口径；文案由 `render`/`renderFile` 原样展示；`summary` 计入该文件（总 add/remove 为 0），TUI 单行提示仍可用 |
| `ChangeDiffTest.java`（+1 例） | `oversizedCurrentFileIsSkippedInsteadOfReadWholly`：先 `cp.record` 记录小基线 `old\n`，再把当前文件写成 `10MB+1` 字节；断言 `render` 清单含「当前文件超过 10MB,跳过行对照」、`renderFile` 含「跳过行对照」 | 先红后绿锚点 |

说明：
- 检查在 `try` 内读取 `oldText` 之后、读取 `newText` 之前；若 `Files.size` 抛 `IOException`（权限等）仍按既有 `catch (Exception)` 归为「二进制或非 UTF-8,跳过行对照」，不引入新异常路径。
- 文件小于/等于 10MB 的行为、已删除文件、改回原样、二进制等既有路径不变。
- `MAX_CELLS` 块级兜底仍保留（防行数多但字节小的文件把 LCS 表撑爆），本批只补字节侧上界。

---

## 2. 先红后绿

将 `ChangeDiff.java` 临时回退到 HEAD，跑 `-Dtest=ChangeDiffTest`：

- **旧实现：Tests run: 14, Failures: 1**
  - `oversizedCurrentFileIsSkippedInsteadOfReadWholly:144` —— 旧实现整读 10MB+1 文件并给出 `+1 -1` 正常计数，不含「当前文件超过 10MB,跳过行对照」
- **恢复本轮实现后**：全量 **2710 例（2706 通过 / 4 跳过）**、JaCoCo 门禁通过、BUILD SUCCESS。

---

## 3. 验证

| 项 | 结果 |
|---|---|
| 全量 `mvn -B test` | **Tests run: 2710, Failures: 0, Errors: 0, Skipped: 4** · `All coverage checks have been met` · BUILD SUCCESS |
| 基线数字 | 测试 2709→2710（+1）；主源 114 文件 / 30,913 行；测试 245 文件 |
| 既有测试删除 / 弱化 | 无；`ChangeDiffTest` 既有 13 例（含 `escapedBaselinePathIsSkippedInsteadOfDumped`、`normalizeNeverThrowsOnIllegalPathChars` 等）全部原样保留并通过 |
| 文档同步 | 本报告；`OPEN-ITEMS.md` 头部/§0/§2.30；`README.md` 状态行与导航；`docs/srs.md`；`docs/工程记录-迭代过程.md` |

---

## 4. 已知边界

- 10MB 阈值沿用 `Checkpoints.MAX_BLOB_BYTES`（不另造新常量）；若未来调整快照上限，`/diff` 当前文件上界自动跟随。
- 0~10MB 区间内仍可能因行数极多走 `MAX_CELLS` 块级兜底（粗但不会 O(n×m) 爆内存），本批未改。
- 快照文件本身仍直接 `readString`：其写入受 `Checkpoints` 10MB 限制，读取异常落入既有「二进制或非 UTF-8」分支。
- `OPEN-ITEMS §3.7` 发布治理（LICENSE 选型 / 0.7 发布物挂载 / CI 引擎验证）仍为唯一需 owner 决定事项，未动。

---

## 5. 交付清单

- [x] `ChangeDiff.changes` 当前文件超 `Checkpoints.MAX_BLOB_BYTES` 时跳过整读并明确提示
- [x] 新增 1 例测试（旧实现 1 失败 → 恢复后全量 2710 例绿）
- [x] 报告 + `OPEN-ITEMS.md`（§0/§2.30）/ `README.md` / `docs/srs.md` / `docs/工程记录-迭代过程.md` 同步
- [x] 提交 + 推送（`git ls-remote origin refs/heads/master` 与本地 `rev-parse HEAD` 比对）