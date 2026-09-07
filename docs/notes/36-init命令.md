# 36 · /init 命令学习与设计(round 35 计划)

> 学习记录(2026-09-07)
> 目的:实现 `/init` 斜杠命令,创建 `.jcc/settings.json` + `.mcp.json` 默认模板,
> 免去用户手动写配置的摩擦。
> 输入:SettingsManager 加载机制 + Cli 斜杠路由 + McpConfig 格式。

---

## 1. 现状审计

| 组件 | 位置 | 行为 |
|---|---|---|
| **SettingsManager** | `tool/SettingsManager.java` | 读 `~/.jcc/settings.json`(全局) + `<cwd>/.jcc/settings.json`(项目);文件缺失→空默认;解析失败→空默认+日志;加载结果喂给 PermissionGate |
| **Cli 斜杠路由** | `cli/Cli.java` runRepl | `/exit` `/compact` `/model` `/plan` 四个硬编码分支;新斜杠命令直接追加 case |
| **McpConfig** | `mcp/McpConfig.java` | 读 `<cwd>/.mcp.json`;格式 `{"mcpServers":{"名字":{...}}}`;文件缺失→空列表(可选增强);解析失败→警告+空 |
| **PermissionSettings** | `tool/SettingsManager.java` | record: `deny(List<String>)`, `allow(List<String>)`;deny 优先 |
| **PromptSettings** | `tool/SettingsManager.java` | record: `systemAppend(String)` |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | /init 路由 | runRepl 中 `case "/init"` 分支;打印当前目录;检测文件是否已存在 |
| D2 | .jcc/settings.json 模板 | 包含 `deny`/`allow` 示例(注释掉的示例规则);`systemAppend` 为空;JSON 格式 |
| D3 | .mcp.json 模板 | 包含 `mcpServers` 空对象 + 注释说明(标准 JSON 不支持注释,用 `_comment` 字段模拟);帮助用户理解结构 |
| D4 | 已存在处理 | 若文件已存在→提示"已存在,跳过";不覆盖(安全);如需覆盖用 `/init --force`(本轮不做,记录开放项) |
| D5 | 创建顺序 | 先创建 `.jcc/` 目录(Files.createDirectories),再写 settings.json,最后写 .mcp.json |
| D6 | 输出反馈 | 每步打印创建路径;完成后提示"重启生效(全局 settings 需重读)" |
| D7 | 测试 | 写 InitCommandTest:验证模板文件内容合法 JSON;已存在时不覆盖;目录不存在时自动创建 |
