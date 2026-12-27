# 更新日志

本项目在 `0.x` 阶段按 `v0.x.0` 逐级递增发布；逐批审查与改进记录见
`docs/code-review-*.md` / `docs/改进记录-*.md`（统一索引见 [docs/README.md](docs/README.md)），
当前挂账以 [docs/OPEN-ITEMS.md](docs/OPEN-ITEMS.md) 为唯一来源。
`0.9.0` 之后的逐批质量收口仍在该版本线上进行，见 [docs/README.md](docs/README.md)。

## [0.9.0] — 2026-12-17

- 版本推进：`pom.xml` = `Cli.VERSION` = `0.9.0`；`scripts/release.sh` 生成 `dist/jcc-0.9.0/`；tag `v0.9.0`。

- `--serve` 优雅停机：SIGINT/SIGTERM 时停止接收新 `/run`，给在途请求最多 10 秒完成并写入会话，超时才强制停止（`HeadlessHttpServer.stopGracefully`）。
- 当前态文档版本一致性守护：`VersionE2eTest` 校验 `pom.xml` / `Cli.VERSION` / README / README.en / USAGE / SRS / OPEN-ITEMS / 工程记录口径一致。
- 消除 11 条 javac `-Xlint:all` 告警（3 条主源码 + 8 条测试代码），清理 0.8.0 后残留的文档测试数/版本亮点文案。
- 测试 2848 例（2844 通过 / 4 跳过）；新增 `CHANGELOG.md`、Maven Wrapper SHA-256 校验。
- 斜杠命令路由单一来源（§2.8 第一阶段）：`SlashCommands.parse` 统一主名/别名/参数边界，REPL 与 TUI 共用；handler 输出合并留后续。
- 测试覆盖补强（第 28 批）：`WebSearchTool` 增加可注入端点接缝并补齐 9 例本地 HTTP 测试（54.2%→91.8%）；新增 `OpenAICompatContractTest` 11 例覆盖请求体映射与 SSE 边界（73.1%→93.3%）；总指令覆盖率 85.6%→86.5%。
- 定向变异测试与存活点补强（第 29 批）：两类定向 PIT 分别达 `WebSearchTool` 31/38 killed（强度 82%）、`OpenAICompatProvider` 106/122 killed（强度 89%）；补齐环境纯函数接缝与 16 例测试，总指令覆盖率 86.5%→86.6%。
- `CancellableHttp` 直测补齐与变异验证（第 30 批）：新增 11 例覆盖成功/轮询/超时/连接失败/取消/中断/迟到响应关闭，覆盖率 42.0%→98.9%，定向 PIT 11/11 detected（9 KILLED + 2 TIMED_OUT，SURVIVED 0）；总指令覆盖率 86.6%→86.8%。
- OAuth 刷新与 MCP 资源工具洼地补齐（第 31 批）：`OAuthTokenManager` 增加可控时钟接缝并补 3 例（覆盖率 68.6%→100%，定向 PIT 17/18、强度 94%）；`McpResourceTool` description/错误包装补 2 例（覆盖率 65.2%→100%，定向 PIT 8/8）；总指令覆盖率 86.8%→87.0%。
- Providers 环境解析接缝与测试补强（第 32 批）：新增 `resolve(Map, ...)` 纯函数接缝与 5 例测试，覆盖率 62.3%→86.9%，定向 PIT 34/36（94%，强度 100%）；总指令覆盖率 87.0%→87.1%。
- WebFetch 契约与边界补测（第 33 批）：新增 17 例，覆盖率 77.4%→92.3%，定向 PIT 82/97（85%，强度 85%）；总指令覆盖率 87.1%→87.3%。
- MCP 适配层补测（第 34 批）：补 4 例覆盖注册名净化预算、碰撞告警、注销、归属识别与提示词清单/参数透传；`McpTool` 覆盖率 77.9%→94.5%、定向 PIT 45/48（94%），`McpPromptTool` 覆盖率 77.7%→100%、定向 PIT 6/7（86%）；总指令覆盖率 87.3%→87.5%。
- TUI 状态行与按键解析边界补测（第 35 批）：修复 `Tui.footer` 会话标签空白时残留空分隔符；`KeysTest`/`TuiTest` 补 6 例并新增 `TuiEnabledEnvTest` 子进程验证 `JCC_ANSI`/`NO_COLOR`；`Keys` 覆盖率 83.3%→92.0%、定向 PIT 60/61（98%），`Tui` PIT 18/23（覆盖变异全杀，强度 100%）；测试 2793→2800。
- Glob/Read 契约与边界补测（第 36 批）：`GlobToolTest` 补 4 例、新增 `ReadToolContractTest` 12 例覆盖目录清单/权限/行窗与流式预算边界/1M 与 2M 精确边界/markRead 指纹；`GlobTool` 覆盖率 83.3%→94.3%、PIT 16/18（89%），`ReadTool` 覆盖率 81.6%→99.3%、PIT 58/64（91%，无覆盖 0）；测试 2800→2816，总指令覆盖率 87.5%→87.8%。
- Doctor 自检契约与边界补测（第 37 批）：新增 7 例覆盖密钥/渲染/设置分层/hooks 计数/MCP 信任与连接/sessions/connectivity 空与非空模型表；`Doctor` 覆盖率 81.6%→93.7%，定向 PIT 54/58（93%，无覆盖 14→2）；测试 2816→2823，总指令覆盖率 87.8%→88.0%。
- Bash 契约与流捕获边界补测（第 38 批）：新增 `BashToolContractTest` 7 例覆盖 spec/退出码描述/预算边界/StreamCapture 截断与跨块多字节/超时截断提示/stdout+stderr 双超预算装配；`BashTool` 覆盖率 76.4%→92.0%（分支 61.8%→80.0%）；测试 2823→2830，总指令覆盖率 88.0%→88.2%。
- ChangeDiff 契约与边界补测（第 39 批）：新增 10 例覆盖 render/summary 合计、renderFile 选择与未知目标、diffLines 前后缀/空侧/LCS 与 MAX_CELLS 边界、compress 折叠与 2*context+1 边界、400 行截断边界；`ChangeDiff` 覆盖率 87.7%→97.1%、PIT 105/122 detected（86%，无覆盖 0）；测试 2830→2840，总指令覆盖率 88.2%→88.3%。
- OAuthFlow 契约与边界补测（第 40 批）：新增 6 例覆盖 challenge 解析边界、authorizeUrl/urlEncode 字符族、废弃 4 参 exchangeCode、缺/空白 token 与中断恢复；`OAuthFlow` 覆盖率 86.8%→93.9%、PIT 50/57（88%，无覆盖 0）；测试 2840→2846，总指令覆盖率 88.3%→88.4%。
- 文档分层治理与索引（第 41 批）：新增 `docs/README.md` 四层入口与维护规则、`DocsIndexDisciplineTest` 2 例（相对链接存在性 + 根 README 可达性）；测试 2846→2848，总指令覆盖率保持 88.4%。
- 斜杠命令输出槽与共享 handler（第 43 批，§2.8 第二阶段）：新增 `SlashOutput`（full/notice 双槽）与 `SlashHandlers`，迁移 `/tasks`、`/sessions`、`/cleanup`、`/export`、`/audit`、`/mcp` 6 条命令，REPL 取 full、TUI 取 notice；新增 `SlashOutputTest` 7 例，测试 2848→2855，总指令覆盖率 88.4%→88.6%。
- 斜杠命令共享 handler 扩展（第 44 批，§2.8 第二阶段）：再迁移 `/history`、`/usage`、`/mode`、`/todo`、`/effort`、`/trust-hooks`、`/trust-mcp`、`/restore`、`/clear`、`/rewind` 10 条命令到 `SlashHandlers`，统一双槽文案与副作用；`SlashOutputTest` 扩至 13 例，测试 2855→2861，总指令覆盖率 88.6%→89.0%。
- 斜杠命令共享 handler 续并（第 45 批，§2.8 第三阶段）：迁移 `/compact`、`/status`、`/init` 到 `SlashHandlers`，压缩成功/失败/中断、状态页+goal 行与脚手架输出统一双槽；`SlashOutputTest` 扩至 16 例并新增 `SlashHandlersCompactTest`，测试 2861→2865，总指令覆盖率 89.0%→89.1%。
- /diff 共享 handler 与 /tasks 参数边界（第 46 批，§2.8 第三阶段）：`/diff` 迁移到 `SlashHandlers`（TUI 模式不计算丢弃的全文，异常统一包装）；`/tasks killer` 不再误判为 kill 用法；`SlashOutputTest` 扩至 17 例，测试 2865→2866，总指令覆盖率 pre-push 保持 89.1%（本地 CSV 89.2%）。
- 主题与模型列表共享 handler（第 47 批，§2.8 第三阶段）：`/theme` 解析/持久化/双端文案合并为 `SlashHandlers.theme`，TUI 按返回主题名切换调色板；`/models` 多行清单与单行摘要合并为 `SlashHandlers.models`；`SlashOutputTest` 扩至 18 例，测试 2866→2867，指令覆盖率 89.1%→89.3%（本地 CSV）。
- 非打包环境版本回退修复（第 48 批）：`Cli.version()` 的非打包回退由过期硬编码 `"0.8.0-dev"` 改为单一来源常量 `VERSION`；`--help` 首行在 IDE/测试环境恢复显示当前版本；`VersionE2eTest` 新增 `runtimeVersionFallsBackToSingleSourceConstant`，测试 2867→2868，覆盖率保持 89.3%（本地 CSV）。
- `/doctor` 共享 handler（第 49 批，§2.8 第三阶段）：静态项收集、子命令解析与双端用法文案合并为 `SlashHandlers.doctor`，REPL 同步 / TUI 后台探测行为保持；`SlashOutputTest` 扩至 19 例，测试 2868→2869，指令覆盖率 89.3%（本地 CSV）。
- `/plan` 共享 handler（第 50 批，§2.8 第三阶段）：切换/文案/resume 提示合并为 `SlashHandlers.plan` 与 `planToggle`，`Fullscreen.planToggle` 保留委托；同步校准 `SlashCommands` 过时注释；`SlashOutputTest` 扩至 20 例，测试 2869→2870，指令覆盖率 89.3%（本地 CSV）。
- `/model` 解析与文案共享（第 51 批，§2.8 第三阶段）：无参查询文案、空白参数判定与目标模型名解析合并为 `SlashHandlers.model`，REPL/TUI 状态重建保持原样；`SlashOutputTest` 扩至 21 例，测试 2870→2871，指令覆盖率 89.3%（本地 CSV）。
- `/goal` 校验器与控制命令分类收口（第 52 批，§2.8 第三阶段）：`GoalRunner.validatorFor` 统一 `JCC_GOAL_VALIDATE_CMD` 验证器构造，`isControlCommand`/`isControlArg` 统一 busy 放行白名单；`GoalRunnerTest` 扩至 10 例，测试 2871→2873，指令覆盖率 89.4%（本地 CSV）。
- `/help` 命令索引生成收口（第 53 批，§2.8 第三阶段）：TUI 索引生成迁至 `SlashHandlers.helpIndex`，`Fullscreen.helpText()` 保留委托，REPL 完整帮助不变；`SlashOutputTest` 扩至 22 例，测试 2873→2874，指令覆盖率 89.4%（本地 CSV）。
- `Cli` 拆分第一步（第 54 批，§2.8 收尾起步）：完整帮助文本抽到 `cli/CliHelp`，`Cli.help` 保留同签名委托，`--help` 与 REPL `/help` 输出逐字不变；`Cli.java` 2694→2592 行，测试维持 2874 例，指令覆盖率 89.4%（本地 CSV）。
- `Cli` 拆分第二步（第 55 批）：`--serve` 装配与优雅停机抽到 `cli/ServeMode`，`Cli.run` 一行委托；鉴权拒绝/退出码/hook 语义不变；`Cli.java` 2592→2543 行，测试维持 2874 例，指令覆盖率 89.4%（本地 CSV）。
- `Cli` 拆分第三步（第 56 批）：`--resume` 会话装配抽到 `cli/CliResume`，`Cli.run` 改调 `CliResume.resumeHeadless/resumeSession`；同步统一 `Cli`/`CliHelp`/`ServeMode`/`CliResume` 为 LF 并补尾换行；`Cli.java` 2543→2421 行，测试维持 2874 例。
- `Cli` 拆分第四步（第 57 批）：doctor、`/mcp` 面板、`/audit`、`/usage`、`parseLongOr`/`parseIntOr`、`clip` 移到 `cli/CliReports`，`Cli` 保留同签名委托；校准 `OPEN-ITEMS` 主源码文件数为 120；`Cli.java` 2421→2196 行，测试维持 2874 例。
- `Cli` 拆分第五步（第 58 批）：`/trust-hooks`、`/trust-mcp`、`/sessions`、`/cleanup` 与会话搜索迁入 `cli/CliReports`，`Cli` 保留全部同签名委托；`Cli.java` 2196→1992 行，测试维持 2874 例。
- `Cli` 拆分第六步（第 59 批）：`historyNotice`、`normalizeTheme`/`persistTheme`、`applyMode`、`printStatus`/`statusLines` 迁入 `cli/CliReports`，`Cli` 保留同签名委托；`Cli.java` 1992→1900 行，测试维持 2874 例。
- 发布治理（第 60 批）：新增 MIT `LICENSE` 并更新 README/README.en 许可段；`.gitee/workflows/build.yml` 由 GitHub Actions 语法改写为 Gitee Go 流水线（`build@maven`、JDK 21、Maven Wrapper 全量测试+打包+jar 冒烟），云端实际运行待 Gitee Go 插件/套餐验证；测试维持 2874 例。
- 变异测试分片（第 61 批）：`scripts/pitest.sh` 增加 `PIT_PACKAGE` 分片入口；实测 `session` 包 194 mutations / 110 killed（57%）/ strength 67% / line coverage 82%（16s）；`tool`/`loop` 分片仍受 Minion TIMED_OUT 阻碍，全三包旧基线保留。
- 提示词内容信任边界（第 62 批）：`Cli.assembledSystemPrompt` 追加模型侧「内容信任边界」声明，明确项目 JCC.md/skills/commands/agents 注入内容为低优先级上下文数据；README 同步注明硬信任门仍未实现；测试 2874→2875，指令覆盖率 89.4%。
- 许可证切换（第 63 批）：按 owner 决定将第 60 批 MIT 调整为 Apache License 2.0，补齐官方全文 `LICENSE`、`NOTICE`、`pom.xml` `<licenses>` 元数据与 README/README.en 许可段。
- 用量持久化账本（第 64 批）：从远端旧 spike 分支 `spike/workbuddy-t1-23-usage-persistence`（`8dfed99`）手工移植并适配当前架构；新增 `UsageRecord`/`UsageLedger`，在会话转写持久化逐调用 `type=usage` 记录（resume/compact/rewind/reset 重建时保留/重发），`/usage` 支持 `--detail [all]` 与 `--rebuild` 派生聚合视图（REPL 多行 / TUI 单行）；加固缺失 source 默认估算、非法 derivedFrom 判过期、派生视图走 `PathSafety.atomicReplace` 原子写；测试 2875→2893，指令覆盖率 89.3%（pre-push 摘要；本地 CSV 89.35%）。
- 用量账本复核修正（第 65 批）：按独立复核收紧用量账本——`Session` 以消息锚点把 usage 行按原时序交织回转写（`/sessions` 首条摘要跳过 usage 行）；派生视图改为按会话落盘 `<项目键>/<会话id>.json` 且 stale 校验 `derivedFrom` 归属；未知 token 不并入已知合计，聚合新增 `unknown*` 计数、明细显示 `?`；tracker 缺失但已有持久化记录时不再自称“尚无用量”；`/clear` 文案注明用量记录保留；新增 AgentLoop→Session 落盘集成测试与参数/隔离/未知值测试 9 例，测试 2893→2902，指令覆盖率 89.4%（pre-push 摘要；本地 CSV 45634/51013≈89.46%）。
- 用量账本复核补强（第 66 批）：按独立复核低风险建议补强——`UsagePersistenceTest` 新增非 identity preserved 连续两次 compact、旧版本头部 usage 转写 resume 后 compact/rewind、相对 derivedFrom 基于 cwd 解析、Windows 大小写不敏感归属 4 例；`CliUsageCommandTest` 新增 `--detail all` 的 TUI notice 指回 `/usage --detail all` 1 例；`SlashHandlers` 的 `--detail all` notice 同步带 `all`；`UsageLedger.rebuild` 补 `@throws IllegalArgumentException` 与 `fileFor` 净化碰撞说明 Javadoc；测试 2902→2907，指令覆盖率 89.4%（pre-push 摘要；本地 CSV 45651/51022≈89.47%）。
- 项目提示词硬信任门（第 67 批）：`ProjectTrust.Kind.PROMPTS` 逐文件指纹授权项目提示词注入面（根/子目录 `JCC.md`、`.jclaudecode/skills|commands|agents`、项目 `settings.json` 的 `systemAppend`）；未授权项目文件在 `ProjectContext`/`Skills`/`AgentRoles`/`SettingsManager` 加载期逐项跳过、全局层照常生效；新增 `/trust-prompts [confirm]` 两步制与 `JCC_TRUST_PROJECT_PROMPTS=1` 逃生口，`/doctor` 标出跳过数量，TUI 拒绝盲 confirm；新增 `ProjectPromptsTrustTest` 5 例并更新依赖项目提示词的既有测试，测试 2907→2912，指令覆盖率 89.5%（pre-push 摘要；本地 CSV 46484/51929≈89.51%）。
- 账本边界与 CI 路径收口（第 68 批）：`UsageLedger.fileFor` 对含非法路径字符的 sessionId 净化后附加原文 SHA-256 前 8 位（`a/b` 与 `a_b` 不再撞名，`.`/`..` 不得逃出项目目录，正常 id 保持原名）；`Session.repairOrphanToolUses` 补占位 tool_result 时按旧消息边界前移 `usageAnchors`，compact 重建后 usage 仍位于占位结果之后、下一条消息之前；Gitee Go 流水线迁正到实际读取路径 `.workflow/master-pipeline.yml` 并移除 `.gitee/workflows/build.yml`（云端仍受插件 JDK 21 支持限制）；新增 2 例测试，测试 2912→2914，指令覆盖率 89.5%（pre-push 摘要；本地 CSV 46585/52044≈89.51%）。
- 派生视图文件名可写性收口（第 69 批）：`UsageLedger.fileFor` 对点前缀、超过 64 字符或撞 Windows 保留设备名的 sessionId 也采用有界前缀加原始 id 短哈希，哈希分支完整派生文件名最多 62 字符，普通 id 路径不变；新增超长与 `CON` 实际重建用例，旧实现 2 红、修复后全绿；测试 2914→2916，本地 CSV 46670/52130≈89.53%。
- PIT 三包分片基线刷新（第 70 批）：沿用 `PIT_PACKAGE` 原入口并修复 `JCC_MVN_CMD` 带参数时的命令包装，未排除测试或调整超时，`tool` / `loop` / `session` 均完成 `BUILD SUCCESS`（合计 2649 变异）；分片 detected/KILLED/TIMED_OUT 精确状态写入脚本说明与第 70 批记录。默认全三包实测 36 分 37 秒仍未汇总后主动停止，不生成或冒充全包新基线。
- 改进记录流水线迁入仓库（第 71 批）：新增 `scripts/jclaude-batch-doc/`，包含事实包、火山方舟初稿、18 项校验、人确认落盘与一键入口，保留 Coze Code 节点校验同源副本；新增 23 个 Python 单元测试（逐规则失败、同源对拍、HTTP 截断重试、accept 流程、临时 git 仓库端到端），`.gitignore` 忽略 `.secrets/`，同步使用说明与文档索引。仅迁移 `jclaude-batch-doc` 本地版，未迁 Coze 画布工厂/运行桥或其它流水线；Java 生产/测试代码未改，Java 基线维持 2916 例。
- OAuthTrigger 覆盖补强（第 72 批）：`OAuthTriggerTest` 新增三参默认超时重载与阻塞等待中断路径用例，断言 `IOException` 包装、`InterruptedException` cause 与线程中断标记恢复，并锁定默认 180s；定向 3 例通过，完整 Maven 回归 2917 例（2913 通过 / 4 跳过），`OAuthTrigger` 指令覆盖 52/67→61/67（77.6%→91.0%），无生产代码改动。
- OAuthTrigger 满覆盖（第 73 批）：模拟浏览器全链路用例改走三参默认超时重载，补齐正常返回路径；完整 Maven 回归 2917 例（2913 通过 / 4 跳过）与 JaCoCo 门禁通过，总指令覆盖 46680/52130≈89.55%，`OAuthTrigger` 指令 67/67、分支 2/2（100%），无生产代码改动。
- PathSafety 定向变异补强（第 74 批）：`PathSafetyTest` +8 例覆盖 `atomicReplaceFrom` 成功/属性保留/失败清理、陈旧非匹配 `.tmp` 与目录保护、`resolveInside` 成功路径、越界目录链接过滤等；修复失败时只读 tmp 未被清理的问题（`deleteTempQuietly` 先清 DOS 只读位再重试删除）；定向 PIT 52/60 KILLED（87%，原 40%），完整 Maven 2925 例（2921 通过 / 4 跳过），总指令覆盖 46711/52151≈89.57%。
- 流水线审查修正与指标对齐（第 75 批）：`jclaude-batch-doc` 命令日志不再输出显式传入的 API key，鉴权/网络/解析错误不再进入 token 翻倍重试；新增两条回归（含旧提交泄露负例），Python 测试 23→25 例全绿。完整 Maven 2925 例（2921 通过 / 4 跳过），同步 README/英文 README 的当前测试数与流水线使用说明。

- 改进记录发布保护（第 76 批）：复核临时副本后再发布，限制文件名并保护并发写入；校验退出码依据规则结果。补两种截断信号的独立测试，Python 25→30 例。

- 服务启动前校验（第 77 批）：缺少 `JCC_HTTP_TOKEN` 时 `--serve` 不再留下空会话；新增离线发行包检查脚本，完整包级验收未完成。Java 2925→2926 例。

## [0.8.0] — 2026-12-17

- 第 1~25 批分期 Code Review 收口：代码技术挂账清零（取消边界、有界读取、路径健壮性、`/diff` 当前文件大文件保护、CLI 路径参数非法字符等）。
- 测试 2710 例（2706 通过 / 4 跳过），JaCoCo 指令覆盖率 85.8%。
- 版本号由 0.7.0 推进至 0.8.0（`pom.xml` = `Cli.VERSION`），发布物由 `scripts/release.sh` 生成到 `dist/jcc-0.8.0/`。

## [0.7.0] — 2026-10-02

- 全屏 TUI、MCP（stdio/HTTP，含动态 tools/list_changed）、生命周期 hooks 六事件、WebSearch/WebFetch、`/goal` `/sessions` `/tasks`、无头三格式 + `--serve` 等能力面落地；完整清单见 README 路线图。

## 更早版本

- `v0.4.0`、`v0.5.0`、`v0.6.0` 见仓库 tags 与 [docs/工程记录-迭代过程.md](docs/工程记录-迭代过程.md)。
