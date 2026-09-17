# 420 - 远程 CI(R513):门禁改测"已提交的 HEAD" + 推后校验 origin/master

> 提升规划中期第一项落地。目标:根治 R506 事故类别("工作区绿、提交树缺文件,
> 推出去的 HEAD 是红的")。

## 1. 托管 CI 调研结论(为什么不用 Gitee Go)

- Gitee Go 的 Maven 单测插件官方文档核对(2026-09):Maven 支持 2.2.1~3.6.3,
  **JDK 只到 6/7/8/9/10/11/13/17 —— 没有 21**;本仓虚拟线程依赖 Java 21,托管 runners
  编译都过不去。
- `.gitee/workflows/build.yml`(round 20,GH 语法 + temurin 21)引擎是否实际执行
  无法在本机验证(R506 红头也没被它拦住);保留作第三层,不指望。
- 结论:**确定性防线放在本地两层** —— 门禁 v2(推前)+ 推后校验(推后)。

## 2. 门禁 v2:测"已提交的 HEAD",不再测工作区

R509-511 的门禁在工作区跑 `mvn test` —— R506 事故(实现没 git add)时工作区当然是绿的,
**事故类别根本没被覆盖**。v2 在 `git worktree add --detach <tmp> HEAD` 的干净临时
worktree 里跑全量:测的才是"将要被推送的那棵树";未提交的改动不随 push 走,
本就不该参与门禁。复用 R511 的 Maven 解析(版本倒序/cygpath/退出码语义化),
`multiModuleProjectDirectory` 在 cd 进 worktree 之后解析(自动指到临时树)。
trap 保证 worktree 清理;`JCC_PREPUSH_REF` 可换被测 ref(推后校验复用同一脚本);
`JCC_CHECK_TAG` 区分日志前缀(pre-push / post-push)。

## 3. 推后校验:`scripts/post-push-verify.sh`

fetch origin master → 以 `JCC_PREPUSH_REF=origin/master` 复用门禁 —— 校验**远端真正
的内容**(防其它机器/其它线绕过本机门禁的推送、逃生口强推等一切漏网)。

## 4. 三分支实测(全部真实跑过,不是看代码推断)

| 分支 | 怎么造的 | 结果 |
|---|---|---|
| ③ 全绿 | Git Bash 跑 `pre-push-check.sh`(HEAD) | ✅ exit 0,BUILD SUCCESS,52s(worktree 全量重编+950 例) |
| ① 事故复现 | 手动 worktree 检出 HEAD 后删掉 `PermissionGate.java`(精确复刻 R506) | ✅ COMPILATION ERROR(红)—— 缺文件在 worktree 口径下必现,门禁据此拦截 |
| 推后校验 | 提交推送后跑 `post-push-verify.sh`(origin/master) | ✅ exit 0,59s —— 本次推送即门禁 v2 的端到端实战(pre-push 钩子自动拦截并放行) |

(分支 ② 环境问题 → exit 2 在 R511 已实测,逻辑未动。)

**本机调用要点**(HOME 指向沙箱,PortableGit ssh 找不到 known_hosts):
fetch 需要 `GIT_SSH_COMMAND="C:/Windows/System32/OpenSSH/ssh.exe"` 环境变量
(git 原生支持,不改仓库配置);post-push-verify 首跑即踩到并据此记录。

## 5. 文档

- README 新增"推送门禁与提交树校验"小节(门禁语义 + 推后校验 + 托管 CI 取舍);
- 逃生口 `JCC_SKIP_PREPUSH=1` 保留(显式跳过,留痕使用)。
