# 50 · /help + .env.example 文档同步(round 49)

> 文档同步(2026-09-08)
> R48 新增 JCC_MAX_DIRECT_TOOLS 环境变量,需同步 /help 与 .env.example。

---

## 变更清单

| 文件 | 变更 |
|---|---|
| Cli.java help() | 新增 `JCC_MAX_DIRECT_TOOLS` 环境变量说明行 |
| .env.example | 新增 `JCC_MAX_DIRECT_TOOLS` 注释说明段 |

## 设计决策

| # | 决策 | 内容 |
|---|---|---|
| D1 | help 文案 | `JCC_MAX_DIRECT_TOOLS  工具直发上限(默认50),超出时仅发核心工具+ToolSearch按需发现` |
| D2 | .env.example | 注释形式:`# JCC_MAX_DIRECT_TOOLS=50  # 工具直发上限(>阈值时仅发核心工具+ToolSearch)` |
