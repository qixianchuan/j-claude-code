# 314 · 细致 review:代码质量/文档正确/注释完善(R375 段补充,round 375)

> 审查轮(2026-09-09)。应用户要求对 R356~R375 段做"细致 review":不查安全逻辑(前轮已审零缺陷),专查代码质量、文档正确性、注释完善性。范围:段内 4 个生产文件改动区 + 3 个测试文件 + 同步文档。

---

## 1. 发现与处置(3 修 5 记)

### 已修(本轮)

| # | 位置 | 问题 | 处置 |
|---|---|---|---|
| F1 | SRS FR-31 | `/clear` 标注"**v0.33 已实现**",但版本头 v0.34 的触发项恰是 /clear——R369 写标注、R370 推版本,两轮间未回改,**版本标注错误** | 改为"v0.34 已实现" |
| F2 | PalettePersistenceTest.themeFieldWinsOverEnvDefault | 首行断言为三目嵌套怪写法(`assertEquals("plain", fromName(...toString())==null ? "" : ...)`):等价于恒比较 `fromName(...)` 是否为 null,再取三目分支——**恒真式,无验证力**,是 R360 首版留下的残迹 | 删除恒真断言,保留下方有效断言;类注释"round-trip"一并修正(无用例覆盖 round-trip);顺带统一缺文件断言的访问器(userColor 与其余三路一致) |
| F3 | Palette.from javadoc | "文件不存在/非法 JSON/无 theme 字段/未知取值,一律回落 fromEnv"——**不准确**:未知取值走 fromName 回落 defaults,不经过 fromEnv;两者在"env=plain 时"结果不同(env 路径仍尊重 env,defaults 路径不尊重) | javadoc 改为两路分别描述:前三路回落 fromEnv,未知取值经 fromName 回落 defaults |

### 记录不修(理由)

| # | 位置 | 观察 | 理由 |
|---|---|---|---|
| O1 | Cli L471 提示行 | "/theme 仅 TUI 可用"出现在 REPL /model 提示里,但 TUI 用户看不到这行(REPL 专属),文案指向正确 | 无误导,保持 |
| O2 | Fullscreen helpNotice | "/clear 清空会话"后索引仍提示"详情见 README 命令表",TUI 内不可点跳转 | 终端环境无超链接语义,既有惯例 |
| O3 | Session.reset javadoc | "由调用方负责向用户确认/提示"——双端实现均为"执行后提示"而非"执行前确认",/clear 无二次确认 | 这是设计选择(轻量命令不做确认),javadoc 语义仍成立(调用方负责告知后果);若未来加确认,改双端实现而非注释 |
| O4 | Palette javadoc 类注释 L10 | "fromEnv() 对未知取值必须显式回落"——现实际回落逻辑在 fromName,fromEnv 委托之 | 类注释描述的是设计取舍原则而非实现位置,保持 |
| O5 | SessionResetTest | `systemSummary()==null` 断言依赖"compactions 清空→summary 派生为 null"的实现细节(非直接字段) | 恰好是行为契约(用户可见结果),保留反而更有价值 |

## 2. 质量总评(对照三维度)

- **代码质量**:生产 4 文件改动区风格与周边一致(注释密度、fail-soft 模式、包私有测试面纪律);无死代码、无未用导入(F2 清理后);锁纪律/不可变性正确(前轮已审);
- **文档正确**:命令表/SRS/README 与代码行为一致(本轮修 F1 后);版本标注链(v0.2/v0.33/v0.34)经核对全部对齐;
- **注释完善**:新增方法 javadoc 齐全且含依据回指(notes/xxx Dn);F3 修正后无错误注释。

## 3. 重要事项:工作区外来改动(未处理,待定)

审查过程中发现工作区有**非本会话产生**的未提交改动:`PermissionGate.java` + `PermissionGateTest.java`(+3 用例,451 总数来源),内容为安全加固(裸 CR 注入防护、deny 复合命令拆段、git config/tag/branch/remote 移出只读白名单),注释标注"round 340 审查"。本笔记不代为提交——**来历与去留待用户定夺**。451 与文档基线 448 的 3 例差即源于此;若该改动最终采纳,需另起轮次补审计笔记。

## 4. 验证

- mvn test **451**(448+外来 3)全绿,BUILD SUCCESS;本段自身净改动:SRS 1 行、javadoc 2 行、测试清理(-3 行),基线用例数不变(448 中本段部分)。
