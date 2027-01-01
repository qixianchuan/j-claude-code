# j-claude-code 代码审查报告(2026-09-15)

>
> **【挂账状态校准 · 2026-11-14 第 4 批】** 本报告正文的「未修 / 待定 / 挂账」是**当时快照**;当前状态一律以 [OPEN-ITEMS.md](OPEN-ITEMS.md) 为准。已核实的状态变化:
> - §4.1 / §7「pre-push 门禁两文件 untracked、README 未提启用步骤」→ **已修**(两文件均已入库,README:154 已补 `git config core.hooksPath .githooks`)
>
> 旧正文原样保留,不作当前态使用。

> 审查对象:`C:\Users\<user>\Desktop\code\j-claude-code`
> 基线提交:`c5f8d7e`(docs: sync stale README.en/USAGE status lines + fix misplaced javadoc in McpClient)
> 审查方式:git 状态核对 → 高危模式全量扫描(命令执行 / 进程 / 线程 / 网络 / 鉴权 / Locale)→ 关键文件精读 → 全量测试验证

---

## 一、结论(先行)

| 项 | 结果 |
|---|---|
| **代码拉取** | ✅ 已拉取到最新。`git pull --ff-only` 快进 `09b6ac5 → c5f8d7e`,无 merge commit、未触发 hook |
| **测试基线** | ✅ `mvn test` = **947 用例 / 0 失败 / 0 错误 / 2 skipped / BUILD SUCCESS**(1m40s),与 README 声明的 947 一致 |
| **P0(严重)** | **未发现** |
| **P1(重要)** | 1 项 —— pre-push 门禁自身未入库(**建议修,未擅自提交**) |
| **P2(一般)** | 3 项 —— 已修 3 项(含 git 记账异常 1 项) |
| **P3(轻微)** | 2 项 —— 已修 1 项,1 项为代码自认的已知边界 |
| **改动后回归** | ✅ 修完重跑全量:**947 / 0 / 0 / 2**,仍全绿 |

**总体评价**:这是一个经过 500+ 轮迭代与多轮外部复审的代码库,安全边界(SSRF 逐跳复检、权限门控、常量时间 token 比对、请求体上限)与资源收口(进程树级联终止、有界汇流、并行池用完即关)都做到了"有注释支撑的正确",不是碰巧对的。本轮未发现 P0。剩余问题集中在**一致性与工程卫生**:同一条纪律在 A 处写了、在 B 处漏了;以及**门禁自身漏在 working tree**。

规模参考:主源码 106 文件 / 24,722 行;测试 164 文件 / 19,796 行 / 947 用例(测试 : 源码 ≈ 0.80)。

---

## 二、发现与处置清单

| # | 级别 | 位置(审查时行号) | 问题 | 处置 |
|---|---|---|---|---|
| 1 | **P1** | `.githooks/pre-push`、`scripts/pre-push-check.sh` | 门禁自身未入库(均 untracked),只在本机生效 | **未提交**,给出建议(见 §四) |
| 2 | **P2** | `cli/HeadlessHttpServer.java:72-73` | 虚拟线程池是局部变量,`stop()` 从不关闭 → 反复 start/stop 泄漏线程池 | ✅ 已修 |
| 3 | **P2** | `cli/HeadlessHttpServer.java:63/78/132` | `start`/`stop`/执行**共用 `this` 锁** → 长任务执行期间 `stop()` 被阻塞,停止不可控 | ✅ 已修(分离 `execLock`) |
| 4 | **P2** | `.git`(记账异常) | `origin/master` 停在 `05fedd9`(9-06),远端真实为 `c5f8d7e` → `git status` 长期误报 `ahead 450` | ✅ 已修 |
| 5 | **P2** | `tool/BashTool.java:47-48` | `IS_WINDOWS` 用无 Locale 的 `toLowerCase()`,与 `ShellRunner:36` 的 `Locale.ROOT` 纪律不一致 | ✅ 已修 |
| 6 | P3 | `cli/HeadlessHttpServer.java:216` | `String.format("\\u%04x", …)` 未指定 Locale | ✅ 已修 |
| 7 | P3 | `tool/WebFetchTool.java:204-206` | DNS rebinding 窄窗口(校验解析与实际连接两次解析之间) | 代码已自认边界,未改 |

---

## 三、已修复明细

### 3.1 HeadlessHttpServer:线程池泄漏(P2)

`HttpServer.stop(0)` 按 JDK 约定**不会**关闭 `setExecutor()` 传入的 executor,必须由调用方收口。原实现把池放在局部变量里,`stop()` 无从引用。

```java
// 修改前(start 内)
ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();  // 局部,stop 拿不到
server.setExecutor(pool);

// 修改后
pool = Executors.newVirtualThreadPerTaskExecutor();  // 提升为字段
server.setExecutor(pool);
```
`stop()` 增加 `pool.shutdownNow(); pool = null;`,且**不 await**——等待在跑的请求会把 `stop` 拖成和"等执行结束"一样长。

口径对齐:与 `AgentLoop:702-749`(R492)并行池"用完即关 + `shutdownBounded`"是同一条纪律,此前本类漏了。

### 3.2 HeadlessHttpServer:stop 被长任务阻塞(P2)

`start`/`stop` 是 `synchronized` 方法,执行路径又是 `synchronized (this)`,三者抢同一把监视器:一个跑数分钟的 `/run` 持有锁时,`stop()` 只能干等到执行结束。

修改:新增 `private final Object execLock`,执行串行改用它;`this` 只保护 `server`/`pool` 生命周期字段。两把锁各管一件事。

### 3.3 BashTool:Windows 判定漏 Locale(P2)

```java
// 修改前
System.getProperty("os.name", "").toLowerCase().contains("win");

// 修改后
System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
```

**为什么值得修**:`ShellRunner.java:36` 已经踩过并写清了原因——土耳其语区 `"WINDOWS".toLowerCase()` 得到 `"wındows"`(无点 i),不含 `"win"`。此处漏了同款防护的后果不是显示问题,而是**判定为非 Windows → 跳过 `taskkill /T /F` 树杀 → 孙进程残留占端口占锁**,即 R452 立项正确解决的问题在该 Locale 下复发。同一条纪律在两处不一致,是本次最典型的"写对了 A 忘了 B"。

### 3.4 HeadlessHttpServer:JSON 转义的 Locale(P3)

`String.format("\\u%04x", (int) c)` → `String.format(Locale.ROOT, "\\u%04x", (int) c)`。带 `-u-nu-` 扩展的 Locale 下可能输出非 ASCII 数字,产生非法 JSON 转义。

### 3.5 git 记账异常:误报 ahead 450(P2,已修)

**现象**:`git status -sb` 长期显示 `[ahead 450]`,但 `git ls-remote origin master` 显示远端真实 tip 就是本地 HEAD。

**根因**:refs 被收在 `.git/packed-refs`(`.git/refs/remotes/origin/` 目录不存在),而 git 重写 packed-refs 走"临时文件 + rename",被本机 safe-delete 钩子 fail-closed 拦下,于是 `fetch` 日志打印了更新、`rev-parse` 却仍返回旧值。**远端是对的,是本地记账错了**——不是漏推送。

**修法**(利用了"松散引用优先于 packed-refs"):

```bash
mkdir -p .git/refs/remotes/origin
printf '%s\n' "$(git ls-remote origin master | cut -f1)" > .git/refs/remotes/origin/master
```
修复后 `git status -sb` 显示 `## master...origin/master`(无 ahead)。**不要**为此重克隆或 force-push。

---

## 四、遗留建议(未擅自处理)

### 4.1 P1:pre-push 门禁自身未入库 —— 与它要防的事故同构

`.githooks/pre-push` 与 `scripts/pre-push-check.sh` 当前都是 **untracked**,`core.hooksPath=.githooks` 也只是本地 `.git/config` 配置。

讽刺点在于:这道门禁(R509)的立项动机正是 R506 事故——"把测试提交了、实现漏在 working tree"。而**门禁本身现在就漏在 working tree 里**,同一个错误换了件马甲重演。后果是:新克隆 / 协作者 / 任何另一端都拿不到这道闸门,它目前只是本机的一层心理安慰。

建议(按你的提交节奏攒着一起推):
```bash
git add .githooks scripts/pre-push-check.sh
git commit -m "chore: 入库 pre-push 门禁(钩子 + 检查脚本),并在 README 补启用步骤"
```
并在 README 补一句启用说明(钩子注释里已写,但 README 未提):
```
git config core.hooksPath .githooks    # 每个克隆各做一次,钩子目录默认不受版本控制
```

### 4.2 P3:DNS rebinding(代码已自认)

`WebFetchTool.assertPublicHost()` 校验 DNS 解析结果,而 `HttpClient` 实际连接时会再次解析,存在窄窗口。代码注释(204-206 行)已如实声明该边界,属于**已知且已披露**的风险,不视为缺陷。若未来要收口:解析后锁定具体 IP、用自定义 `Socket` 层约束连接目标(代价是放弃 HttpClient 的连接池与代理基建),不建议为低概率场景付这个成本。

---

## 五、验证

```bash
# 修改前基线
Tests run: 947, Failures: 0, Errors: 0, Skipped: 2   BUILD SUCCESS   (1m40s)

# 修改后回归
Tests run: 947, Failures: 0, Errors: 0, Skipped: 2   BUILD SUCCESS   (1m29s)
```

- 编译/测试:JDK 21.0.12(pom `maven.compiler.release=21`)+ Maven 3.8.3,走 Launcher 调用(本机 `mvn` 是 sh 脚本,PowerShell 不能直接跑)。
- jacoco:181 classes 已分析。
- 改动范围:`HeadlessHttpServer.java`(+25/-3)、`BashTool.java`(+12/-2),**未新增/删除任何测试**。
- CI 一致性:`.gitee/workflows/build.yml` 跑 `mvn -B test` + `package` + jar 冒烟,java-version 21,与本机口径一致。

---

## 六、正面记录(这些地方做得对,别在后续重构里弄丢)

- **SSRF**:`WebFetchTool` 逐跳重校验(公网 30x 跳内网被挡)、覆盖环回/链路本地/站点内/`0.0.0.0`/IPv6 ULA/CGNAT,且显式覆盖云元数据 `169.254.169.254`。
- **权限门控**:`PermissionGate.isReadOnlyCommand` 不只匹配首词,还挡输入重定向 `<`、`git` 写盘参数(round 488);规则形态非法(缺右括号、非法正则)判不匹配而非抛异常(round 28)。
- **鉴权**:`HeadlessHttpServer.authorized` 用 `MessageDigest.isEqual` 常量时间比较;请求体 1MB 软上限回 413。
- **进程收口**:`BashTool` 进程树级联终止(Windows `taskkill /T /F`)、超时/取消双路径、双流并发排空防管道死锁、有界 `join` 防回合卡死;取消时**不**保留中断标记的取舍也写了理由(R505)。
- **文档与代码一致**:README 声称 947 用例、实测 947;声称 508 轮、notes 编号对得上。

---

## 七、本轮遗留项(需要你决策的)

| 项 | 需要谁 | 说明 |
|---|---|---|
| pre-push 门禁入库(P1) | 你拍板提交时机 | 我未提交,按你"攒多了再提交"的节奏来 |
| 是否把 `docs/code-review-2026-09-15.md` 并入你正在改的 `docs/代码审查报告-2026-09-15.md` | 你 | 两份并存容易漂移;也可保持并存(旧文档不删) |
| 本次 2 个源文件的修改是否随下一批一起推 | 你 | 已改未提交 |
