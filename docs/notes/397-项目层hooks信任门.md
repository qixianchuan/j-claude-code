# 397 - 项目层 hooks 信任门(R488,半成品交接补完)

> 2026-09-13。**接手别人的半成品**:第二轮代码审查(notes 见
> `docs/代码审查报告-2026-09-13.md`)报出 44 项,对方开始改 P0 但停在了最后一跳。

## 1. 交接时的实际状态

| 文件 | 状态 |
|---|---|
| `PermissionGate`(`<` + git 写盘参数) | ✅ 改完,但 **无锁定测试** |
| `Checkpoints`/`PathSafety`(越界/绝对 blob/非法字符) | ✅ 改完,但 **无锁定测试** |
| `JccPaths.globalTrustFile` | ✅ 新增(被 HooksTrust 引用) |
| **`HooksTrust.java`** | ⚠️ **新建但全仓零引用** ← 缺陷在这 |
| `McpConfig`/`StdioTransport`(审查 §2.2 环境变量外泄) | ❌ 未动 |

**形态**:典型的"算出来但没被消费"——指纹算法、台账读写、env 逃生口解析全写好了,
**没有任何调用方**。788 例测试全绿,功能 100% 空转(编译器和测试都抓不到)。

## 2. 补的那一跳

- `SettingsManager.loadHooks(Path cwd)` 接上信任裁决:
  项目层 hooks 只有在**指纹已登记进台账**或 `JCC_TRUST_PROJECT_HOOKS=1` 时才合并,
  否则整层跳过 + 三行可操作警告(说明原因、指纹前 8 位、怎么授权)。
  全局层永远生效(用户自己机器上的文件,不存在 clone 即中招)。
- 新增 `/trust-hooks`(双端):**先打印 hooks 段原文**(informed consent,不摘要替代)
  再写台账;幂等;明确"下次启动生效"与"改动后需重新授权"。
- `doctor` 的 hooks 检查:未信任时显式标注"项目层 hooks 未信任已跳过"——
  否则用户会以为"我配的 hook 没生效",而真因是信任门在拦。
- 台账位置加 `-Djcc.trust.file` 覆盖:既给用户搬迁台账的正规手段,
  也让测试能走**真实生产链路**(AgentLoop → Hooks.load → 信任门)而不碰真实 HOME。

## 3. 断言与变异验证(本轮的验收门)

新增 6 个测试类/用例组(共 +13 例):

| 断言 | 变异验证结果 |
|---|---|
| 未信任项目层 hooks 不进规则集(`ProjectHooksTrustTest`) | 回退信任门 → **红** ✅ |
| 未信任项目层 hook 不启动进程(端到端到"进程是否被拉起") | 回退 → **红** ✅ |
| 授权后同一链路真的执行(反向断言,防恒绿) | — |
| hooks 段改动后旧授权失效(记指纹而非布尔值的原因) | 回退 → **红** ✅ |
| `cat < /etc/passwd`、`diff <(id)`、`git diff --output=f` 不免确认 | 去掉 `<` → **红** ✅ |
| manifest 越界 path 不写入 cwd 外 | 回退 `resolveInside` → **红** ✅(越界文件真的被写出来了) |
| 绝对 blob 不被当数据源(任意文件读写) | 回退 `resolveBlob` → **红** ✅(`SECRET-CONTENT` 真的覆盖了目标文件) |

**变异验证中抓到两个测试质量问题**(这正是它不是形式主义的原因):
1. `AgentLoopHooksTest` 的端到端断言最初**在异步钩子线程起来之前**就断言"没执行"
   → 缺陷态下也通过(假绿);补 800ms 等待后才真红。
2. 检查点的篡改用例最初把"path 越界"与"blob 绝对路径"**混在一条**里 ——
   blob 校验先抛异常把条目跳过,掩盖了 path 越界那一处(回退 `resolveInside` 时测试仍绿)。
   拆成两条独立用例后,两处缺陷各自可被单独探测。

## 4. 被顺手修正的既有测试

- `LegacyLayoutCompatTest.hooksStillLoadFromLegacyDir`、`AgentLoopHooksTest`:
  原本经生产路径加载**项目层** hooks,信任门生效后语义变化——改走显式信任
  (前者用 `forceTrust=true` 重载,后者用临时台账),并各自写明"与信任正交"的注释。
- 新增 `untrustedProjectHooksDoNotBlockTool`:同一份 hooks 未授权时不得影响裁决
  (loop 级反向断言)。

## 5. 未做与移交

- **审查 §2.2(`.mcp.json` stdio server 继承父进程环境 → API key 可外泄)仍是 P0 未动**,
  下一轮优先:进程启动确认 + `ProcessBuilder.environment()` 白名单化。
- 审查报告其余 40 项(19 中 + 18 低)按报告 §4 的 P1~P3 排期。
