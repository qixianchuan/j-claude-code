# 325 - Skills 与自定义命令(soloncode-ref 精读)

> 轮 E 学习输入。参照:`soloncode-ref/soloncode-cli/release/skills/*/SKILL.md`、
> `release/commands/memory.md`、`AgentFlags.getHarnessHome()` 的 `skills/`/`commands/` 目录约定。

## 1. 参照设计的本质

1. **SKILL.md = frontmatter(name/description)+ 正文**:name 即目录名,description 是
   模型判断"何时用它"的唯一依据;正文是按需加载的详细指令
2. **commands/*.md = 单文件命令**:frontmatter description + 正文即提示词模板
   (如 memory.md 的"整理记忆"指令)
3. **两层目录**:全局 `~/.soloncode/{skills,commands}/` + 项目级工作区目录
4. **加载即注入**:技能清单进系统提示词(名+描述),正文按需读取——
   不把全部技能正文塞进上下文(与 Claude Code 的渐进式披露同源)

## 2. 落地到本项目

| 参照 | 本项目 |
|---|---|
| `~/.soloncode/{skills,commands}/` | `~/.jclaudecode/{skills,commands}/` + 项目级 `.jclaudecode/{skills,commands}/` |
| SKILL.md frontmatter | 同格式(简单 `---` 分隔的 key: value,自解析零依赖) |
| 提示词注入 | `SkillLoader.appendSkillSection(systemPrompt)`:清单(名+描述+路径)附在动态段前;模型用 Read 工具按需读正文 |
| 命令展开 | REPL/TUI 输入 `/name [args]` → 读 commands/<name>.md 正文作为用户消息发送(args 追加在尾部);与斜杠命令表冲突时内置命令优先 |

## 3. 设计要点

- `SkillLoader` 纯静态工具类:解析容错(缺 frontmatter/缺字段跳过并警告)、
  项目级覆盖全局同名(后者优先)、顺序按名称排序(输出稳定)
- 命令展开在 REPL/TUI 各自入口最前端:先查内置命令表,未命中再查自定义命令
- 单文件读入缓存不做:命令展开是低频路径,直接读盘

## 4. 验收口径

- `~/.jclaudecode/skills/<name>/SKILL.md` 出现在系统提示词清单中(测试构造临时目录)
- 自定义命令 `/name` 展开正文发送;未知 `/name` 不误吞(仍走模型对话)
- 内置命令(/clear /rewind /model…)优先级高于自定义命令
