# 47 · System prompt git 上下文增强(round 46 计划)

> 学习记录(2026-09-07)
> 目的:注入当前 git 分支 + 是否有未提交修改到动态上下文块,辅助 agent 感知 repo 状态。
> 输入:Cli.assembledSystemPrompt()(L278-296)+ SystemPrompts.build 签名审计。

---

## 1. 现状审计

| 组件 | 现状 |
|---|---|
| assembledSystemPrompt(L278) | 调 `SystemPrompts.build(override, append, cwd, osName)`;参数:用户覆盖/项目追加/cwd 路径/操作系统名 |
| 动态上下文块 | 由 SystemPrompts.build 组装,注入 cwd/platform/date;无 git 信息 |
| AgentLoop 系统提示词 | resolveSystem():摘要前置 + systemPrompt;每轮请求携带;不含 repo 状态 |

**缺口**:agent 执行 git 操作时不知道当前分支(如 `git push` 不知道目标分支),也不能感知有未提交修改(可能建议 `git status` 而非直接修改文件)。Claude Code 的 system prompt 会注入 `branch: main` 和 `dirty: true/false`。

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 信息源 | `git rev-parse --abbrev-ref HEAD`(分支名) + `git status --porcelain`(dirty);git 不可用或非 git 仓库→省略(不报错) |
| D2 | 注入方式 | assembledSystemPrompt 中追加 git 信息到 systemPrompt 尾部,格式: `\nGit: branch=main dirty=true` |
| D3 | 调用时机 | 启动时一次(不每轮调 git,性能开销);resume 沿用原始分支信息 |
| D4 | 测试 | 验证含 git 信息字符串;非 git 目录无 git 行;git 不可用时仍正常 |
