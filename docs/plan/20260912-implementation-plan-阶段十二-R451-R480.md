# 阶段十二 · 实施规划（R451~R480）

> 2026-09-12。主题：**修复沉默缺陷 → 打通交互断点 → 深化扩展面 → dogfooding 收官**。
> 框架 30 轮（含 2 轮弹性），按价值推进，每段末都是可交付状态，可提前收官。

## 1. 规划输入：三路侦察

延续阶段十一方法论（内向审计 > 向外对标），派三路侦察后对关键结论逐条亲核：

| 侦察方向 | 产出 |
|---|---|
| 工作流断点走查 | 14 条候选（中断/多行/会话管理为第一梯队），另确认重试、SSE 看门狗、进程两级清理等 6 项已达标 |
| 悬置候选池核实 + 扩展深化 | 7 条悬置候选：2 条确认为有意设计（G60 只读隔离、/rewind 与 /restore 正交）、1 条部分存在、4 条真缺口；发现 hooks 合并 bug |
| 非功能与工程债 | 确认网络重试/native 零反射守护/API key 卫生达标；挖出 Bash 孙进程、deny 大小写、settings 静默吞错三类"沉默缺陷" |

**五处关键事实已亲自核实为真**（不臆测，全部有文件:行号）：
1. `SettingsManager.appendHookLayer` 只搬 preToolUse/postToolUse/stop，**漏 userPromptSubmit**——G70 的配置面失效（SettingsManager.java:180-184）
2. `PermissionGate.matchRule` 大小写敏感；PowerShell 命令名不区分大小写 → `Bash(Remove-Item*)` 挡不住 `remove-item`（PermissionGate.java:504-517）
3. Bash 超时只 destroy 直接子进程，孙进程级联终止缺失（BashTool.java:174-183，注释自认）
4. busy 时 ESC/Ctrl+C 均 no-op，底层 stream 无 cancel 句柄（Fullscreen.java:336-347）
5. 文档工具数三处矛盾：README:27 说 10、README:282 说 12、ARCHITECTURE.md:43/65 说 8，实际 13（含 Goal）

## 2. 段一 · 沉默缺陷核销（R451~R455，5 轮）

本段全部是"不报错但坑用户"型——延续阶段十一"文档说的和代码做的不一样是最高优先级缺陷"的结论。

| 轮 | 主题 | 要点 | 验收 |
|---|---|---|---|
| R451 | 配置不再静默失效 | ① 修 `appendHookLayer` 漏搬 userPromptSubmit（附回归测试：两层各配一条 UPS 规则都要执行）；② SettingsManager 加已知键清单，类型不符/未知顶层键打 stderr 警告（deny 写成字符串必须警告，不得静默跳过） | 两层 hooks 合并全事件；坏配置有警告且会话可继续 |
| R452 | Bash 进程树级联终止 | 超时路径：Windows `taskkill /PID <pid> /T /F`，POSIX `descendants().forEach(destroy)` 再 destroy 本人；行为测试（起孙进程，超时后断言无存活） | 超时的 `npm run dev` 不再残留占端口 |
| R453 | deny 大小写不敏感 | Bash 工具的 spec 匹配改 `regionMatches(true,…)`；Bash 的正则路径追加 CASE_INSENSITIVE；非 Bash 工具保持敏感（文件路径大小写在 Linux 有语义） | `Bash(RM*)`/`Bash(Remove-Item*)` 能挡对应小写命令；Read 规则行为不变 |
| R454 | 重试判定与残留清理 | WithRetry 的 IOException 分支改按异常类型（SocketTimeoutException/ConnectException/SocketException）判定，文案匹配降为兜底；会话 .tmp 残留清理 | 中文 Locale/Windows 文案不漏判可重试错误 |
| R455 | 文档工具数统一 | README 两处 + ARCHITECTURE 两处统一为 13 并补 Goal 行；命令表抽查一遍防同型漂移 | grep 无矛盾数字 |

## 3. 段二 · 交互断点（R456~R466，11 轮）

第一、二梯队工作流断点。核心原则：**取消/中断不破坏既有语义**——已产增量不重试（DeltaTrackingListener 现约定）、退出码 130 语义保留。

| 轮 | 主题 | 要点 |
|---|---|---|
| R456-457 | 会话中断（2 轮） | ① stream 链路加 cancel 句柄（TurnRequest→Provider→IdleGuard）；② TUI busy 时 ESC=取消当前轮（Ctrl+C 保持退出语义）、REPL 出 Ctrl-C 处理；③ 已生成部分文本按"取消即保留已输出+转写落盘 [中断]"处理；headless 130 退出码不变 |
| R458-459 | 多行输入与粘贴（2 轮） | ① TUI Shift+Enter/Alt+Enter 插换行、Ctrl+Enter 提交；接 bracketed paste（顺带修 emoji/增补平面静默丢弃）；② REPL 约定：行尾 `\` 续行、空行提交；粘贴检测尽力而为并如实标注限制 |
| R460-461 | 会话管理（2 轮） | ① meta 加 name 字段 + `/sessions rename <id> <名>`；② `/sessions` 交互式选择器（双端）+ `/sessions find <关键词>`（grep 转写）+ `/sessions rm <id>`（回收站语义，防误删需确认） |
| R462-463 | 后台任务管理（2 轮） | ① `/tasks kill <n>`（ProcessHandle.destroy，级联同 R452）；② 轮末检查已完成任务并把尾部输出注入对话（可关 JCC_BG_NOTIFY=0）；③ 核实多进程 seq 撞号（BackgroundTasks.nextSeq 目录 max+1 竞态），证实则加 UUID 尾缀 |
| R464-465 | 输入辅助（2 轮） | ① REPL Ctrl-R 历史反查 + TUI 上箭头历史召回（与滚屏冲突用 Shift+上）；② REPL 斜杠命令/模型名前缀补全提示；TUI 轻量方案（TAB 已被面板占用，不动） |
| R466 | token 实时增量（弹性） | SSE message_delta usage 增量 → 状态栏流式更新；价值中等，段内余力不足则留池 |

## 4. 段三 · 能力与深化（R467~R477，11 轮）

| 轮 | 主题 | 要点 |
|---|---|---|
| R467-468 | WebSearch 工具（2 轮） | 无 key 方案：可配 `JCC_WEBSEARCH_BASE_URL`（默认公共端点），结果解析为标题/URL/摘要；readOnly=true；复用 WebFetch 的域检查与代理；失败降级提示走 WebFetch |
| R469-470 | MCP 动态化（2 轮） | ① 消费 `tools/list_changed` 通知→重拉清单替换注册表（带去重与告警）；② 同名 server 前缀冲突启动告警；③ 死连接上的工具调用给可读错误（"该 server 已断开，重启会话恢复"） |
| R471 | hooks 事件扩充 | 新增 PreCompact/SessionStart 两事件（fire-and-forget，stdout 不注入；与既有四事件同 loader） |
| R472-473 | PreToolUse 改写 input（2 轮） | hook stdout 合法 JSON（`{"permissionDecision":"allow","updatedInput":{…}}`）时改写工具入参再执行；只允许字段级收窄（如 path 限内、command 加安全前缀）不允许扩权；默认关闭需 settings 显式开 |
| R474 | 权限审计日志 | 裁决落 `<JCC_HOME>/audit.jsonl`（time/tool/rule/verdict/cwd）；`JCC_AUDIT=0` 关；文件自身防膨胀（超过 10MB 轮转） |
| R475 | 检查点深化 | MAX_KEEP 进 settings（默认仍 20）；`/restore` 无参列出含路径清单；恢复前显示将覆盖文件数 |
| R476 | 子代理 tools 白名单 | agents/*.md frontmatter 支持 `tools:` 字段，只能从只读四件套里**收窄**不能扩权（安全边界不变）；parse 校验未知工具名告警 |
| R477 | /export 图片落盘（弹性） | 导出时把有 sourcePath 的图片拷到 `jcc-export-assets/` 并改写 `![](…)`；余力不足留池 |

## 5. 段四 · 收官（R478~R480，3 轮）

| 轮 | 主题 | 要点 |
|---|---|---|
| R478 | dogfooding 补验 | 用 jcc 0.7.0-SNAPSHOT 在本仓跑一轮真实任务（带图片输入 + /doctor + /diff 全链路），记录发现并当轮修复 |
| R479 | native 与交付 | 若用户已在真实终端跑过 `release.sh native`：冒烟 0.7.0 native；否则保持待办并更新 dist 校验链说明 |
| R480 | 版本收官 | 0.6.0 → 0.7.0（pom=VERSION，G24 守护）；收官盘点笔记；SRS/README/工程记录同步 |

## 6. 砍掉的候选（进候选池，附触发条件——防止未来重复评估）

| 候选 | 不做的理由 | 触发条件 |
|---|---|---|
| G60 worktree 隔离 | 子代理硬编码只读四件套，"互踩"前提不存在 | 出现可写子代理需求 |
| statusline/output-styles | 触发条件未到 | 用户要求自定义状态行 |
| MCP sampling/elicitation/roots | 无需要回应的 server，纯预留=死代码 | 遇到真实 server |
| Notebook/Jupyter 工具 | 目标用户群暂无此需求 | 数据类项目需求出现 |
| skills 脚本形态（scripts/*.sh） | 安全面大（要过权限门）收益存疑 | 技能确实需要携带可执行脚本 |
| settings 条件配置/local.json | 单项目自用阶段无差异配置需求 | 多项目差异需求出现 |
| shell 补全 / winget / scoop | CLI 旗标不到 20 个，分发单人 | 对外发布 |
| 转写文件追加写重构 | 现有原子重写+坏行容错达标，重构风险>收益 | 千行会话出现实测卡顿 |
| TokenEstimator 缓存 | 当前规模无体感 | 长会话实测估算耗时 |
| MCP 运行期重连 | 牵涉注册表状态，先给可读错误（R470 已含） | 长会话 server 崩溃成为常态 |
| MCP resources/subscribe、prompt 补全 | 依赖 notification 消费落地后的真实需求 | R469-470 落地后出现需求 |

## 7. 纪律（沿用 + 新增）

- **攒批提交**：每段末一次提交推送（用户既定偏好），段内不逐轮提交
- **测试零删减**：760 → 预计 +90~110；既有断言改动必须在注释写明口径变更原因
- **反向断言**：新能力默认不改变既有行为（R456 取消不影响 130 语义、R472 默认关闭、R474 审计默认开但可关且不影响裁决性能路径、R467-468 无网时行为同今日）
- **段末可收官**：每段末都是完整可交付状态；R466/R477 为弹性轮，跳过不影响收官
- **风险声明**：R456-457 是本阶段唯一触碰流式协议核心的改动，cancel 必须在"已产增量不重试"的既有约定上做，避免取消后重发造成输出重复
- **顺序弹性**：段一五轮必须最先（沉默缺陷优先级高于一切新功能）；段二段三轮次可按当轮实际情况微调主题，但不动段边界
