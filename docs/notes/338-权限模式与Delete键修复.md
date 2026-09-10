# 338 - 权限模式扩展 + Delete 键修复(soloncode-ref 精读 + review 收口)

> 阶段三 轮6。两个来源:①soloncode-ref 的 `CliShell.handleHITL:454` 权限档位与
> `GeneralGroupDo.sandboxMode`;②外部 review 的 P1「CSI 序列解析错误,按 Delete 直接退出应用」
> (经核实现仍开着)。

## 1. Delete 键:一个"按键即退出"的解析缺陷

`Keys.read` 解析 `ESC [ xyz` 时**只认单字节终结符**,于是 `ESC[3~`(Delete)的 `3` 落进
`default -> new Key(Type.ESC, 0)`,被当成**裸 ESC**;而 `Fullscreen` 在非 busy 状态下
收到 ESC 就 `running.set(false)` —— **按一下 Delete,应用直接退出**。
残下的 `~` 还会被当普通字符插进输入框。

**修复**:按 CSI 规范把**参数字节整段吃掉**再按终结字节分派:
`1~/7~`→HOME,`4~/8~`→END,`3~`→DELETE,`5~/6~`→翻页;无法识别的序列(`ESC[2~` Insert、
`ESC[1;5A` Ctrl+Up)返回新的 `Type.IGNORE` **整段吞掉** ——
**绝不退化成裸 ESC**,因为在这里"退化"等于"退出应用"。SS3 分支同改,并补齐了 `C`/`D`/`H`/`F`。

Delete 顺便接上了真实动作:`deleteForward()`(删光标处字符),与 Backspace 互为反向。

## 2. 权限模式:acceptEdits 与 sandbox

| soloncode-ref 档位 | 本项目对应 | 语义 |
|---|---|---|
| `acceptEdits` | `Mode.ACCEPT_EDITS` | **只**免确认 `Edit`/`Write`,且**仍限工作区内** |
| `sandboxMode` | `Mode.SANDBOX` | 只读工具 + 工作区内写 + Bash 只读命令,其余**一律拒绝** |

**两条边界是刻意留住的**:

- **acceptEdits 不放开 Bash**:免"编辑"不能被顺手用成免"命令"——那是最常见的权限滑坡
- **acceptEdits 仍限工作区内**:区外编辑继续询问。免确认是省一次交互,不是放大爆炸半径

**sandbox 的优先级高于 `bypassAll`**:沙盒是"更严"的档位,如果
`--dangerously-skip-permissions` 能把它打开,这一档就没有存在意义。故 sandbox 判定
**排在 bypass 之前**(deny 规则仍在最前,`deny 压倒一切`不变)。

**为什么 sandbox 不做"路径启发式过滤 Bash"**:靠正则猜一条 shell 命令会不会写到工作区外,
既拦不住(`cat > /tmp/x`、`python -c "open('/etc/passwd','w')"`)又容易误伤。
本仓的口径是**可执行的硬边界**:沙盒里 Bash 只允许只读白名单命令,其余拒绝。

## 3. 交互入口

`/mode [default|acceptEdits|sandbox]`;`/status` 的权限模式行同步显示。
**模式与 plan 互斥**:切模式即清 plan,`/plan` 切回 default ——
两者同时打开会出现"sandbox 里套着 plan"这类无法解释的状态。

## 4. 刻意取舍

- **不给 bypass 做 `/mode` 值**:它只能从启动旗标进入,避免在会话里手滑把整机交出去
- **不引入完整 CSI/ANSI 解析库**:零依赖红线;本次只补齐"带参序列"这一类真实踩到的缺陷
- **G18(Tab 补全)本轮记录决策而非实现**:补全必须拦截 Tab 并读取当前行,
  现有 `BufferedReader` 注入面做不到,需要 jline-reader;而 notes/293 已定案不引入该依赖。
  本轮不动这一决策,维持"记录在案"状态(与 R356 先例一致)

## 5. 验收

- `ESC[3~` → DELETE,且**序列后的字符不被吞**(`ESC[3~ab` 读出 DELETE 后能读到 `a`,无残留 `~`)
- `ESC[1~`/`ESC[7~`/`ESC[4~`/`ESC[8~`/`ESC[5~`/`ESC[6~` 正确映射
- 未识别序列 → IGNORE,且**不产生裸 ESC**
- acceptEdits:区内 Edit/Write ALLOWED;区外 Edit ASK;**Bash 写命令 ASK**
- sandbox:只读/区内写/只读命令 ALLOWED;写命令、区外读写 **DENIED**;
  **开 bypass 后仍 DENIED**;`deny` 规则依旧压倒一切
- default 模式行为逐条不变(反向断言)
- +13 用例(KeysTest +4、PermissionGateModeTest 9)
