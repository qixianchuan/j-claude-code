# 437 · 删路径锚定与 walker 收敛

> 2026-10-20 · 承接 `code-review-2026-10-18-变更集复审.md` §2.2(删路径未锚定)与
> §2.3(两套越界实现并存)。本批只动“目录遍历/删除如何防越界”,不改工具语义。

## 1. 问题

| 位置 | 旧实现 | 风险 |
|---|---|---|
| `BackgroundTasks.deleteRecursively` | `Files.walk(dir)` → `sorted(reverseOrder)` → `delete` | Windows junction 在 NOFOLLOW 语义下仍是目录,walk 会下钻;先删目标目录里的真实文件,再删 junction |
| `Checkpoints.deleteRecursively` | 同上 | 同上 |
| `Checkpoints.deleteQuietly` | 同上(空检查点清理) | 同上 |
| `GlobTool` / `GrepTool` | 各自 `Files.walk(root)` + `subtreeContainmentFilter(cwd)` | 读路径有两套入口,新增 walker 仍可能漏挂 |

> 作用域:`BackgroundTasks`/`Checkpoints` 的 `dir` 来自 `~/.jcc` 自有资产目录,不是 cwd、
> 不是模型入参。因此这是**纵深防御**(资产目录被污染时才可达),不是当前可利用漏洞。
> 但一旦触发,后果从“读越界”升级为“删越界”,值得补。

## 2. 改法

### 2.1 新增两个统一入口

`PathSafety`:

- `containedWalk(cwd, start)`:读路径统一入口,`Files.walk(start)` + 子树锚定过滤器;
- `deleteRecursively(containmentRoot, dir)`:删路径统一入口,`walkFileTree` + `isInside` 锚定。
  - `dir` 自身越界 → `IOException`(宁可留下,不可误删);
  - 子目录越界 → `SKIP_SUBTREE`,并在跳过时**显式删除链接本身**;
  - 单项删除失败只留下,不中断其余清理;根不可遍历仍抛 `IOException`,保留原“清理失败”语义。

### 2.2 替换调用点

| 调用点 | 改为 |
|---|---|
| `GlobTool` / `GrepTool` 的 walk | `PathSafety.containedWalk(ctx.cwd(), root)` |
| `BackgroundTasks` 启动失败占位清理 | `PathSafety.deleteRecursively(root, dir)` |
| `BackgroundTasks.prune` | `PathSafety.deleteRecursively(root, dirs.get(i))` |
| `Checkpoints.prune` | `PathSafety.deleteRecursively(root, dirs.get(i))` |
| `Checkpoints.deleteQuietly` | `PathSafety.deleteRecursively(root, dir)` |

### 2.3 一个实测教训

首版只靠 `postVisitDirectory` 删除被跳过的 junction。Windows 实测:区外文件确实保住了,
但 junction 链接残留,父目录非空、整体清理失败(`PathSafetyDeleteTest` 首跑红)。

修法:在 `preVisitDirectory` 判定越界时**先删链接本身**,再返回 `SKIP_SUBTREE`。
删除 reparse point 不会动目标内容;这样既不穿透,也不留残链。

## 3. 测试

新增 `PathSafetyDeleteTest` 4 例:

| 用例 | 覆盖 |
|---|---|
| `deletesNormalTree` | 普通目录树完整删除,根保留 |
| `windowsJunctionInsideTreeDoesNotDeleteOutside` | 目录内 junction:区外文件保留,任务目录(含链接)删净 |
| `windowsJunctionAsTargetIsRefused` | 待删目录自身是 junction:抛 `IOException`,区外内容保留 |
| `posixSymlinkDirDoesNotDeleteOutside` | POSIX 符号链接目录:只删链接,不删目标 |

Windows 用例用 `mklink /J`(免特权);POSIX 用例按 OS 条件跳过,避免在 Windows 上假绿。

## 4. 验证

| 项 | 结果 |
|---|---|
| 定向 | `PathSafetyDeleteTest` 4 例(1 跳过)+ `PathSafetyTest` 7 例 + `WalkerJunctionTest` 2 例 + 工具侧 22 例,全过 |
| 全量 | `./mvnw -B -o verify` → **1107** / 0 失败 / 0 错误 / 3 跳过,BUILD SUCCESS |
| 覆盖率 | BUNDLE **79.30%**(35677/44992 指令;较上轮 +0.08pp) |

## 5. 边界

- 只保证**不越出 `containmentRoot`**;根内部的横向 junction(指向同根另一子树)仍可能被跟随,
  属资产目录已可写的前提(攻击者已能改 `~/.jcc`),不在本批威胁模型内;
- 删除仍是**尽力而为**:权限/占用导致单项删不掉时保留现场,不升级为失败;
- `subtreeContainmentFilter` 仍保留(供 `containedWalk` 内部使用),但新 walker 应优先用
  `containedWalk`,不要再手写 `Files.walk + filter`。
