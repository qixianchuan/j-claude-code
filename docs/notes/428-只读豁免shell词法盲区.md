# 428 · 只读豁免的 shell 词法盲区:引号 / 变量展开 / 转义

> 2026-10-05 · 分期分批 code review 第 1 批(安全与命令执行面)发现的 P1,已修(R519)。
> 同轮顺手:git ls-remote 移出只读白名单(P3)、ACCEPT_EDITS 注释与实际行为不符的更正。

## 现象:jshell 直调实证

第 1 批 review 用 jshell 直调 `PermissionGate.isReadOnlyCommand(cmd, cwd)` 复现:

```
[READONLY-ALLOW] cat $HOME/secret.txt      ← 双平台绕过
[READONLY-ALLOW] cat '/etc/hosts'          ← POSIX 绕过(Windows 因 'C: 内嵌冒号 InvalidPathException 意外获救)
[ASK] cat /etc/hosts                       ← 基线:词法正常拦截
[ASK] cat $HOME/.ssh/id_rsa                ← 恰好被敏感段黑名单救下
```

## 根因:token 字面 ≠ shell 语义

此前修的三类洞(round 488 输入重定向 `<`、审查批次 4 符号链接、P1-3 敏感路径段)都建立在
"按空白分词后,token 的字面就是 shell 语义"的前提上。引号与变量展开打破该前提:

- 字面 `$HOME/secret.txt` 不以 `~` / `/` / 盘符开头 → 词法探测不到;
- 文件系统补集(`referencesPathOutsideCwd`)只看得到 cwd 下的同名(不存在)文件 → 探测不到;
- 真正执行的 `sh -lc` / PowerShell 会展开 `$HOME`、剥掉引号 → 读到 cwd 之外的文件。

三个变体同一根因:

| 变体 | 形态 | 生效平台 |
|---|---|---|
| 变量展开 | `cat $HOME/x`、`cat ${HOME}/x`(`$(` 拦不到 `${`) | 双平台(PowerShell `$HOME` 是自动变量) |
| 引号包裹 | `cat '/etc/hosts'`、`cat "/etc/hosts"` | POSIX(引号是其合法文件名字符) |
| 反斜杠转义 | `cat \/etc\/hosts` | POSIX(词法首字符 `\` 探不到) |

违反的正是 round 488 / P1-3 声明的同一条不变量:**只读豁免不得把 cwd 之外的内容喂给模型**。
威胁模型里攻击方是提示注入,`SENSITIVE_READ_SEGMENTS` 黑名单(14 段)天然补不完
(`$HOME/.config/gh/hosts.yml`、`$HOME/AppData/...` 全穿透),不能往清单加条目当修法。

## 修法:含盲区字符 → 一律降 ASK

`isReadOnlyCommand` 在危险标记之后新增一道 `containsShellOpaqueChars`:

- 含 `$` / `'` / `"` → 不享受只读豁免(合法只读命令里极罕见,误伤成本远低于绕过成本);
- 含 `\` → 仅 POSIX 降级(POSIX 是转义符、有词法盲区;Windows 是路径分隔符,
  `cat .\notes.txt` 合法且无盲区,按 `ShellRunner.isWindows()` 区分,避免误伤)。

allow 规则路径**不受**影响:用户显式授权的就是字面命令本身,那是知情选择。

## 验证

- PermissionGateTest 新增 `readOnlyCommandWithShellOpaqueCharsIsNotAutoApproved`:
  7 个绕过形态断言 ASK + POSIX/Windows 双分支(转义降级 / 反斜杠放行)+ 5 个普通只读
  命令不误伤;
- `git ls-remote` 断言翻转(白名单移除:本地只读但向任意 URL 发网络请求,与
  WebFetch/WebSearch 的"网络出口逐次确认"口径一致);
- 全量 1077 测试全绿(1073 + 新增 4)。

## 遗留(本轮不修,已记录)

- AgentLoop.preflightTool 的 `insideCwd` 硬编码 `true`(P2):边界靠各 readOnly 工具自带
  PathSafety 的约定而非机制,新增 readOnly 路径型工具忘做校验即全放行。修法需重排
  Read 的二次询问流,涉及交互语义,留待独立轮次;
- `PathSafety.isInside` 词法快路径用 symlink 形态 cwd、深层用 toRealPath:cwd 经符号链接
  进入时,指向真实位置的绝对路径被误拒(P4 可用性)。
