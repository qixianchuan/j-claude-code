# 39 · TruncateService 路径可读学习(round 38 计划)

> 学习记录(2026-09-07)
> 目的:当截断输出保存到文件时,显示可读路径而非完整绝对路径。
> 输入:TruncateService.java 源码审计(67 行)。

---

## 1. 现状审计

| 维度 | 现状 |
|---|---|
| Result record | `content` + `truncated` + `outputPath`(v0.1 恒 null,预留 v0.2 落盘) |
| truncate 方法 | 按 maxChars 截断 + 追加 `\n[内容过长,已截断]`;不写文件 |
| 调用方 | BashTool(`TruncateService.truncate(content, 0).content()`);其他工具同理 |
| 落盘路径 | `outputPath` 字段已预留,但未实现写文件逻辑;注释说 v0.2 落盘到 `tool-results/` |

## 2. 路径可读设计

当前 outputPath 恒 null,所以"路径可读"的前提是先让 outputPath 有值。但本轮**范围克制**:不做落盘(那需要工具层改造),只做"如果 outputPath 被设置,显示时用相对路径"。

| # | 决策 | 内容 |
|---|---|---|
| D1 | 不做落盘 | v0.2 落盘方案太大,本轮不做;outputPath 保持 null |
| D2 | 路径可读辅助方法 | 新增 `TruncateService.relativePath(Path fullPath, Path cwd)`:若 full 在 cwd 下则返回相对路径,否则保留绝对 |
| D3 | 标注改进 | 截断标注追加 outputPath(非 null 时):`\n[内容过长,已截断 → tool-results/xxx]` |
| D4 | 测试 | relativePath:cwd 内/外两种场景;标注含/不含路径 |
