# 381 - /doctor 环境自检(轮 R444)

> 阶段十一 G68。缺陷台账见 notes/378 §2。

## 1. 要解决的是什么

本仓的失败模式里,"配置没生效"这一类最难自查:

- 按 `--help` 配了环境变量,但名字写错一位 → 静默走默认值
- 把 `skills/` 放进了不会被读取的目录(notes/379 修掉的那个坑)→ 清单是空的
- 旧布局的设置还在生效,但用户以为自己在改新文件
- key 配了、端点不通 → 表现为"AI 好像不太行"
- MCP 声明了 3 个 server,实际连上 1 个 → 工具列表少了一截

这些都不报错。`/doctor` 的作用就是把"静默降级"变成**可见诊断**。

## 2. 九项检查

| 项 | 内容 | 数据来源(与运行时同源) |
|---|---|---|
| 模型 | provider id / 生效模型名 / **来源** | `provider.info()` + `Providers.sourceOf` |
| 密钥 | 是否就位,值只露前 4 位 + 长度 | `Providers.validateKeyExists` 同款 key 名口径 |
| 配置根 | `JCC_HOME` 是否生效、三类根的实际位置、是否仍在旧布局 | `JccPaths` |
| 设置 | 全局/项目两层的**实际读取路径**、是否存在、字符数、规则条数 | `JccPaths.*SettingsForRead()` + `SettingsManager.load` |
| hooks | 三层事件各几条规则 | `SettingsManager.loadHooks` |
| 扩展 | 技能/命令/角色计数 + 扫的是哪两个目录 | `Skills.loadSkills/loadCommands`、`AgentRoles.load` |
| MCP | 声明数 vs 已连接数 | `McpConfig.loadServers` + 工具名前缀去重 |
| 会话 | 本项目会话目录键、可恢复会话数 | `Session.projectKey` / `listSessions` |
| 代理 | **生效**的代理(含通用名回退) | `ProxySettings.describe` |

## 3. 三条设计取舍

**① 密钥只给"前 4 位 + 长度"**
`sk-a…(共 51 字符)` 足够确认"配的是哪把钥匙",又不至于把密钥写进终端滚动历史、
CI 日志或截图。测试里有一条反向断言:输出中不得出现 key 的中段与尾部。

**② 诊断口径必须与运行时同一实现**
代理检查走 `ProxySettings.describe`——我**新加了这个方法**而不是在 Doctor 里
重写一遍 `JCC_HTTPS_PROXY → https_proxy → HTTPS_PROXY` 的回退链。
理由:诊断如果自己另算一套,"诊断说的"和"实际用的"迟早会漂移,
那时的错误信息比没有诊断更害人。新增 `describe` 与 `fromEnvMap` 共享同一条 `firstNonBlank` 调用。

**③ 连通性检查默认不出网**
`/doctor` 只做静态检查(快、无副作用);要验端点连通性用 `/doctor net`,
显式触发一次模型列表拉取。理由:一个"顺手看看状态"的命令不该偷偷联网——
这在代理环境、计费敏感场景下都是麻烦。TUI 侧 `/doctor net` 走后台线程(与 `/models` 同款),
不阻塞渲染循环。

## 4. 模型来源怎么算

需要回答"当前模型名是哪来的",而 `/doctor` 运行时看不到当初的 CLI 旗标。
两个选择:

- **记下 CLI 覆盖**(新增一份可变全局状态)→ 精确,但为一个诊断功能引入状态不划算;
- **反推**:把生效值与 `JCC_MODEL` / `*_MODEL` 比对,相等即说明来源,都不等则只可能是
  `--model` 或内置默认 → 无需新状态。

选了反推(`Providers.sourceOf`)。代价是"`--model` 与 `JCC_MODEL` 恰好同值"时归因不准,
但那种情况下**结论本身没歧义**(就是那个模型名),不影响用户判断。

## 5. TUI 的呈现差异

notice 是单行通道,所以 TUI 只给:计数 + **每个非正常项的摘要**(不列正常项,
否则一行装不下且没有信息量)。全部正常时提示"详情: REPL /doctor"。

两端消费的是同一份 `List<Doctor.Item>`——REPL 用 `Doctor.render`(多行),
TUI 用 `Cli.doctorNotice`(单行),没有第二套检查逻辑。

## 6. 验证

`DoctorTest` 12 例:掩码三态、key 名映射、key 检查三态(缺失/在位/未知 provider)、
代理回退链(通用名识别 + `JCC_*` 优先)、布局检查(干净/旧布局 + `JCC_HOME` 生效态)、
设置规则计数、扩展计数、MCP 未配置、**连通性失败必须变成结论而不是抛异常**、
渲染计数、provider 来源展示。
