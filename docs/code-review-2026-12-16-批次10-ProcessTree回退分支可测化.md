# 分期分批 Code Review · 第 10 批（微批）：§2.19 `taskkill` 失败回退分支可测化

> 审查基线：`b3b048e`（0.7.0，测试 2632 例）→ 本轮后 **2634 例（2630 通过 / 4 跳过）**
> 范围：第 9 批「已知限制」里唯一不依赖拍板、可立即推进的一项 —— OPEN-ITEMS §2.19 的 `taskkill` 失败回退分支没有决定论单测
> 结论：给 `ProcessTree` 加**包内可注入接缝**（不改任何生产调用路径与语义），补 **2 个先红后绿的决定论回归用例**（`ProcessTreeTest` 3 → 5 例）；全量 2634 例绿。
> 当前态以 [`OPEN-ITEMS.md`](OPEN-ITEMS.md) 为准。

---

## 0. 为什么单开一个微批

第 9 批把 §2.19 记为「已修（2026-11-27），但『`taskkill` 返回非 0 → 走 JVM 回退』分支无决定论单测」：同用户活子进程的 `taskkill` 总是成功，不引入注入接缝就造不出确定性的失败条件。本批只做一件事：把「是否 Windows」与「`taskkill` 是否成功」两个外部条件从 `ProcessTree` 的两个公共重载里**外提成包内重载**，测试注入 `ignored -> false` 模拟 `taskkill` 失败，断言回退真的清理了父进程与后代进程。

不改公共 API、不改 `taskkill` 本体、不改任何既有语义；不触碰 OPEN-ITEMS 里依赖拍板的开放项。

---

## 1. 改动（1 个生产文件 + 1 个测试文件）

| 文件 | 改动 | 说明 |
|---|---|---|
| `ProcessTree.java` | 新增工具 `LongPredicate` 导入与两个包内静态重载：`killTree(Process, boolean windows, LongPredicate taskkill)`、`killTree(long pid, boolean windows, LongPredicate taskkill)`；两个 public 重载改为委托 `killTree(x, isWindows(), ProcessTree::taskkill)` | 生产语义逐字不变：`windows=false` 或 `taskkill.test(...) == false` 时走 `descendants().forEach(destroy)` +（pid 变体）`handle.destroy()`。公共签名、`taskkill` 退出码判定、超时/中断回收辅助进程全部未动 |
| `ProcessTreeTest.java` | 新增 2 例：`taskkillFailureFallsBackToDestroyingProcessAndDescendants`、`taskkillFailureByPidFallsBackToDestroyingWholeTree`；新增 3 个辅助：`startTreeWithChild` / `awaitDescendant` / `awaitExit` | 起一个**真正带子进程的父进程**（Windows：`cmd /c ping -n 30 127.0.0.1`；POSIX：`sh -c "sleep 30 & wait"`），等后代进程出现后调用包内重载并注入 `taskkill=false`，断言父进程 `waitFor` 退出且后代 `isAlive()==false`；`finally` 强杀兜底，`assertTimeoutPreemptively` 限时 |

---

## 2. 先红后绿（旧口径模拟）

把两个包内重载临时改回 2026-11-27 之前的旧语义（`Process` 变体：Windows 下丢弃 `taskkill` 结果、不做 `descendants` 拆树；`pid` 变体：Windows 下 `taskkill` 后直接 `return`）后：

- `ProcessTreeTest`：`Tests run: 5, Failures: 2` —— **恰好两个新用例变红**（`taskkillFailureFallsBackToDestroyingProcessAndDescendants` 断言后代 `isAlive()` 仍为 true；`taskkillFailureByPidFallsBackToDestroyingWholeTree` 父进程 `waitFor` 超时），3 个既有成功路径 / 已退出容忍用例保持绿（旧代码的成功路径本来就是好的）
- 恢复本轮实现后：`Tests run: 5, Failures: 0`；测试结束后 `ping` 残留进程计数 0

---

## 3. 验证

| 项 | 结果 |
|---|---|
| 定向 `ProcessTreeTest` | 5 例全绿（3 既有 + 2 新增） |
| 先红后绿 | 旧口径模拟下 `Tests run: 5, Failures: 2`；恢复后 5/5 绿 |
| 全量 `mvn -B test`（PATH 含 git） | **Tests run: 2634, Failures: 0, Errors: 0, Skipped: 4** · BUILD SUCCESS · JaCoCo 门禁通过 |
| 既有测试删除 | 0 行删除（`ProcessTreeTest` 仅新增方法与辅助） |
| 文档同步 | 本报告；`OPEN-ITEMS.md` 头部 + §0 + §2.19 + §4；`README.md` 状态行与文档导航；`docs/srs.md` 状态行；`docs/工程记录-迭代过程.md` 当前位置与本批小节 |

---

## 4. 交付清单

- [x] `ProcessTree` 两个包内可注入重载 + 公共重载委托（生产语义不变）
- [x] `ProcessTreeTest` +2 例先红后绿的决定论回归用例（父进程 + 后代进程都被回退清理）
- [x] 先红后绿实测：旧口径模拟 `Tests run: 5, Failures: 2` → 恢复后 5/5 绿，无残留 `ping`
- [x] 全量回归 2634 例（2630 通过 / 4 跳过），JaCoCo 门禁通过
- [x] 文档同步 + 提交 + 推送（`git ls-remote` 与本地 HEAD 比对）

**已知限制**：本批接缝只覆盖「Windows + `taskkill` 失败 → 回退」的决策分支；`taskkill` 本体（真实退出码判定、5s 超时/中断时 `destroyForcibly` 回收辅助进程）没有注入点，仍由第 9 批的 3 个公共入口用例与代码审查兜底。OPEN-ITEMS 其余开放项（§1.1 / §1.2 / §2.4 / §2.6 / §2.8 / §3 待拍板）未动。