# notes/425 — Locale 纪律收尾清扫 + walk 防护同构推广(R519)

日期:2026-09-25 · 来源:拉取后 8 轮逐模块复审(cli→tool→loop→llm/mcp→安全→tui→卫生)

## 背景

R518 给 Glob/Grep 补了 `Files.walk` 的 `UncheckedIOException` 防护、R509 给
BashTool/HeadlessHttpServer 补了 Locale 纪律,但**同一条纪律在其他文件仍有漏网**。
本轮按复审清单做收尾清扫,全部是同构推广,无新逻辑。

## 修复清单(9 处)

### Locale.ROOT(8 处)

| 位置 | 后果 |
|---|---|
| `tool/TestsPassValidator.java:98`(**P2,最重**) | tr 区误判非 Windows → Windows 上错走 `sh -c`,验证命令全挂。它自己就是 Goal 验证门禁的一环 |
| `cli/Cli.java:789` | 权限确认 y/s/p/n 输入(影响极小,安全方向 DENY) |
| `cli/Cli.java:814` | `JCC_PROVIDER` 判定:tr 区 `ANTHROPIC` → 误选 provider |
| `llm/Providers.java:44` | 同上(双保险,两处都要) |
| `llm/HttpStatusException.java:45` | 响应头取值,Locale 不一致时 miss `retry-after` 等 |
| `mcp/OAuthFlow.java:121` | `%02X` 十六进制(实为一致性卫生) |
| `loop/AgentLoop.java:103` / `loop/TokenEstimator.java:180` | `%.1f` 展示文本 |
| `tool/ReadTool.java:172` | 行号格式化,展示层 |

### Files.walk 防护(3 处,R518 同口径)

- `tool/BackgroundTasks.deleteRecursively`
- `tool/Checkpoints.deleteQuietly` / `Checkpoints.deleteRecursively`

均为删除型 walk:不可读子目录在终端操作时抛 `UncheckedIOException`,
统一转 `IOException` 走各自的"清理失败"分支,不让 RuntimeException 穿透回合。

## 明确不修的

`model/Role.apiName()` 的 `toLowerCase()` 无 Locale:javadoc 已如实记录隐患
(tr 区 `ASSISTANT` → `"assıstant"` → API 拒绝),标注"按要求不修改,仅记录"。
本轮尊重该决定,不在清扫批里夹带逻辑改动。

## 验证

- 全量 `mvn test`:**988 用例 / 0 失败 / 0 错误 / 2 skipped / BUILD SUCCESS**。
- 未新增测试:Locale 修复依赖 JVM 全局默认 Locale,单测无法注入 tr 区
  (改全局 Locale 会污染并行测试),靠全量回归兜底;walk 三处为失败路径
  转译,行为与既有"忽略/失败"分支一致,由既有清理类测试覆盖。
