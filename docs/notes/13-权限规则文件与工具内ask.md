# 13 · 第十轮学习:权限规则文件(settings.json)与工具内 ask

> 学习记录(2026-09-06)
> 目的:v0.2 剩余项 —— 权限规则文件(命令级白名单)+ 工具内 ask。
> 输入来源:官方 Settings 文档(code.claude.com/docs/en/settings,本次精读)+
> notes/04(官方权限口径)+ notes/06(opencode tool lifecycle / Permission.merge)。

---

## 1. 官方 settings 文件的分层与语义

### 1.1 四层文件(按作用域从大到小)

| 层 | 路径 | 谁影响 | 用途 |
|---|---|---|---|
| User(全局) | `~/.claude/settings.json` | 本机所有项目 | 个人偏好、自己的权限规则 |
| Shared project | `.claude/settings.json` | 项目所有人(入库提交) | 团队权限、hooks、环境变量 |
| Project local | `.claude/settings.local.json` | 仅本人在本项目 | 个人覆盖 + **CC 写入"永久允许"规则的地方** |
| Managed | managed-settings.json 等 | 组织强制 | 安全合规(我们不做) |

### 1.2 两个关键语义

1. **局部文件覆盖全局**:local 叠加在 shared 之上;User 层作用于每个项目。
2. **列表合并而非覆盖**(Lists merge instead of overriding):allow/deny 数组是"累加",
   不是某一层把另一层冲掉。deny 在裁决时压倒 allow(notes/04 决策树第 1 步)。

### 1.3 写入位置(抄作业点)

- **Bash 命令"永久允许" → 写 `settings.local.json` 的 `permissions.allow`**
  (在 git 仓库根;jcc 用 `.jcc/settings.json` 等价物)
- 文件修改(Edit/Write)**只到会话结束**,绝不写文件(风险不同,notes/04 §1)
- 破 JSON(注释/尾逗号)= Settings Error,启动时报错(我们:警告后跳过,不崩)

### 1.4 Schema(官方范例,严格 JSON)

```json
{
  "permissions": {
    "allow": ["Bash(npm run lint)", "Bash(npm run test *)"],
    "deny":  ["Read(./.env)", "Read(./.env.*)"]
  }
}
```

---

## 2. 现有实现审计(缺口清单)

| 项 | notes/04 口径 | 当前实现 | 缺口 |
|---|---|---|---|
| 规则语法 | Tool / Tool(exact) / Tool(prefix*) | PermissionGate.matchRule ✓ | 无 |
| 只读命令集 + 首词匹配 | 官方清单 | READ_ONLY_COMMANDS ✓ | 无 |
| 裁决顺序(deny → bypass → 只读 → allow → ask) | 官方 | check() ✓ | 无 |
| **规则持久化** | settings.json 分层合并 | **无**(仅内存 addDenyRule/addAllowRule) | 需 SettingsManager |
| **"允许本次会话"** | Ask Once 语义,Session 内存 | **无**(CLI approver 只有 y/n) | 需 sessionAllows + Approver 决策枚举 |
| **"永久允许(仅 Bash)"** | 写项目 local 设置 | **无** | 需 approve→写 settings |
| **工具内 ask** | ToolContext.PermissionAsker(v0.2) | **死回调**(AgentLoop 传 stub;ReadTool 越界硬拒) | 需接线 + PathSafety 拆分 |

---

## 3. 实现决策(对照官方)

| # | 决策 | 选择 | 理由 |
|---|---|---|---|
| D1 | 规则分层 | 全局 `~/.jcc/settings.json` + 项目 `<cwd>/.jcc/settings.json`;**列表合并,deny 优先** | 直接翻印官方两文件模型 + notes/04 决策树 |
| D2 | 写入永久规则 | 仅 **Bash 命令** 允许永久,写项目文件 `permissions.allow`(exact 规则);Edit/Write 拒绝 | 官方口径:命令可持久,文件修改只到会话(notes/04 §1) |
| D3 | 交互决策枚举 | `ALLOW_ONE / ALLOW_SESSION / ALLOW_FOREVER / DENY`;原 `boolean confirm()` 保留委托 | 不破坏 headless(alwaysDeny/alwaysAllow)与既有测试 |
| D4 | 会话记忆 | `PermissionGate.sessionAllows(Set<String>)`,`allowForSession(rule)`;`Tool(exact)` 形态入内存;不落盘 | FR-20"本次会话存 Session 内存"落地 |
| D5 | 工具内 ask | AgentLoop 把 askPermission 回调做成真实现(走 gate + approver 决策);**ReadTool 越界改为动态询问** | notes/06 opencode tool lifecycle;FR-20 v0.2 |
| D6 | 越界解析 | PathSafety 拆出 `resolve()`(纯解析)+ `isInside()`;Edit/Write 仍硬拒越界 | 读允许问、写保持严格(FR-22) |
| D7 | 破 JSON | 解析失败 → 警告 + 跳过该层,不崩 | NFR-4;官方报 Settings Error,我们降级 |

---

## 4. 落地映射(→ SRS v0.7 / 代码)

| 学到 | 落地 | 说明 |
|---|---|---|
| 分层合并 + deny 优先 | `SettingsManager.load(cwd)` + PermissionGate 构造 | 全局→项目 逐层 merge allow/deny |
| Bash 永久写入 | `SettingsManager.saveProjectAllow(cwd, rule)` | 严格 JSON,数组追加 |
| 会话记忆 | `PermissionGate.allowForSession()` | 内存 Set,决策时并入 allow |
| 决策枚举 | `Approver.PermissionChoice` + `choose()` | CLI 交互 y/s/n/p;headless 不变 |
| 工具内 ask | AgentLoop askPermission 回调 = gate+approver | 无交互层(headless)→ 拒绝 |
| 越界动态问 | PathSafety.resolve/isInside + ReadTool | 读越界问、写越界拒 |
| 破 JSON 容错 | SettingsManager try/catch | 警告+跳过该层 |