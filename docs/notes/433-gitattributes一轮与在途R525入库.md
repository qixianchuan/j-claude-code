# 433 · .gitattributes 一轮 + 在途 R525 入库 + §7.2 兑现(R526)

> 2026-10-17 · 接手第一批动作。承接 `docs/code-review-2026-10-05.md` §7.3 / §7.5:
> `.gitattributes` 单独一轮落地;在途 R525 改动验收后入库;顺带清掉两条新发现的挂账。

## 一、`.gitattributes`:把"事实上成立"固化为"机制上保证"

**影响面评估先于改动**(§7.3 要求的"单独一轮"就做在这里):

- 仓库侧:`git ls-files --eol` 全量实测 **762 个跟踪文件全部 `i/lf`,零例外** —— 存储侧早已
  归一化,本文件**不改变任何已存内容**,`git add -u` 后除在途文件外零 EOL churn;
- 二进制:被跟踪文件里**无任何二进制**(`dist/` 未跟踪,扩展名全量为 md/java/sh/cmd/bat/
  xml/json/yml/properties/example)—— `* text=auto` 不存在误伤面;
- 本机侧:当前工作区已是 sh/mvnw/pom/md 全 LF、cmd/bat 全 CRLF —— 写文件不会引发现场抖动。

**内容**:默认 `* text=auto eol=lf`(覆盖任何机器上的 `core.autocrlf=true`),仅
`*.cmd` / `*.bat` 显式 `eol=crlf`(cmd.exe 对 LF 批处理有已知解析问题,这是真正纠偏的方向),
`*.sh` / `mvnw` / `.githooks/pre-push` 显式 LF(与默认一致,写出为了让口径可复核)。

**验证**:`git checkout-index -a --prefix=target/eol-probe/`(模拟新克隆)逐文件数字节:
mvnw LF=295/CRLF=0、release.sh LF=136/CRLF=0、pitest.sh LF=36/CRLF=0、pom.xml LF=266/CRLF=0、
mvnw.cmd LF=189/CRLF=189、build-native.bat LF=77/CRLF=77 —— 全部符合预期。

**更正 §7.3 的一处判断**:「mvnw.cmd 检出为 LF(有害)」仅对**无 `.gitattributes` +
`core.autocrlf=true` 的新克隆**成立;本地真相源(索引)一直是 LF 归一化、干净。缺的是
检出方向的保险,不是现存缺陷 —— 与本节"被证伪的假设"同性质,补记以免后人按原表复核不上。

## 二、在途 R525 入库(§7.1 已验收,但一直没提交)

§7.1 实测验收过的 6 处改动(`pom.xml` skipTests 同源、`build.yml` 统一 mvnw + pipefail 冒烟、
`release.sh` sha256 选型 + native 缺产物即失败、`pitest.sh` mvnw 优先、README/开发指南 mvnw 口径)
**从未入库** —— 报告写"未被本节改动",但工作区一直在改。本轮连同可执行位暂存随 R526 提交。
同轮新增:`.gitattributes`。

## 三、§7.2 兑现:声称"本轮已补"的裸 `mvn`,实有 3 处未动

文档漂移审计(`git diff HEAD` 对照 §7.2 表格逐项核对)发现:表列 5 处只有 `USAGE.md` 2 处
真实落地;`README.en.md` 2 处(构建段/native 段)与 `docs/srs.md` A4 行仍是裸 `mvn`。本轮补齐:

- `README.en.md`:三、四处 `mvn` → `./mvnw`,并补上中文版独有的「About mvnw」说明块
  (Wrapper 口径 + chmod 提示)—— 中英结构对齐;
- `docs/srs.md` A4:`mvn test` → `./mvnw test`(2 处)。
- **刻意不改**:`README.en.md` 中 `-p "run mvn test"`(prompt 字符串是发给模型的内容)与
  `JCC_GOAL_VALIDATE_CMD` 示例值(恰好演示如何配置外部命令)—— 语义内容,不是构建口径。

**教训**:§7.2 是"报告先行"的又一例。凡表格写「本轮已补」,接手者应对 `git diff` 复核而非
采信;本 note 关闭该缺口时,README.en/srs 的改动与表格行号一一对上了。

## 四、挂账:spike 分支 `workbuddy-t1-23-usage-persistence`(新发现,待拍板)

`8dfed99`(2026-10-17 00:12,基于 `8e1ca02`)**未并入 master,且 432 份笔记无一提及** ——
与"每轮一 note"纪律不符,属知识盲区。走读提交信息后的定性:

- 作者自标「spike 分支,不含主线」,借鉴腾讯 WorkBuddy 计费模型的**逆向结论**
  (原始先行 / 聚合永远是派生 / 实测与估算分列),未搬运任何代码;
- 体量:+1045/-3,7 文件(`UsageRecord` / `UsageLedger` 新增,`Session` / `AgentLoop` / `Cli` 修改),
  新增 15 测试用例、零改动既有用例;自述 `mvnw -o -B test` → 1112 全绿、门禁通过;
- commit message 明确列了未覆盖面(TUI 状态行未接 / 默认档仍读内存累计器 / 无保留期治理)。

**本轮处置**:分支保留、不合入(合入与否是产品决策,不是清理动作);挂账进跟踪表 §4 台账,
状态 `[!]` 待拍板。

## 五、环境事实两条(记录避免后人重踩)

1. **本机 git 不在 PATH**:PowerShell 报"无法将 git 项识别"。winget/注册表指向的
   `D:\software\Git`(2.54.0)是**陈旧注册**,实际最新安装在 `F:\software\Git`(2.55.0.windows.3,
   与 JDK 同在 F:\environment/F:\software 布局)。已把 `F:\software\Git\cmd;F:\software\Git\bin`
   持久写入用户 PATH,并 `git config --global core.quotepath false`(接手评估 §4.2 旧账一并清掉)。
2. **Skipped 2→3 漂移根因**:PATH 无 git 时 `CliGitContextTest.gitRepoReturnsBranchInfo` 的
   `run()` 接住 `CreateProcess error=2` 返回 -1 → 按设计跳过。这是**正确的环境门控**,不是测试缺陷;
   `git ls-remote` 判据同理由(R524 的 fail-not-skip 约定只豁免"环境不可用",见 notes/432)。
   带 git 的 PATH 下复跑:该类 2/2 真跑全过。

## 六、验证【实测】

- `./mvnw -B verify`(PATH 含 git)→ **1097 / 0 失败 / 0 错误 / 2 跳过**,
  `All coverage checks have been met`,BUILD SUCCESS,58s;
- BUNDLE 指令覆盖率 **78.10%**(与 §7.1 pom 注释"实测 0.781"一致,门禁 ≥75%);
- 计数/口径同步:`jcc.jar` 实测 **5,287,236 B(5.04 MiB)** —— 中文版 README「约 2.3MB」与
  USAGE「~2.3MB」是与实现脱节的陈旧数字,一并修正为 ~5MB;测试数 1073→1097、
  笔记数 412→413(编号至 433)按实际文件数同步(README 中英 / srs 头)。
