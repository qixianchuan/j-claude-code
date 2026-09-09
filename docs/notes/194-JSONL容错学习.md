# 194 · 学习:JSONL 会话容错——resume 损坏行处理审计(round 253)

> 学习轮(2026-09-09)
> 来源:源码审计(Session.resume)+ 官方会话持久化惯例(损坏行不中断恢复)。
> 结论:**R254 原计划"实现容错"已不成立——功能已存在**;学习价值转为缺口审计。

---

## 1. 现状审计(源码事实)

| 维度 | 现状 | 位置 |
|---|---|---|
| 坏行跳过+警告 | ✅ 已实现:catch(Exception) 打印行号+原因+内容前 80 字符,不中断恢复(notes/52) | Session.resume L180-184 |
| 空行跳过 | ✅ strip 后 isEmpty continue | L153-156 |
| 未识别行保留 | ✅ transcript.add(trimmed)(session_meta/未知 type 一并写回,不丢数据) | L176-179 |
| 消息级解析 | 未知块类型丢弃、role 非 user 按 assistant | parseMessage L195-212 |

## 2. 官方惯例对照

官方(claude code JSONL 会话)对损坏行同样采取"跳过+警告+继续",
且保证**好行不受坏行影响**——部分损坏的会话仍可恢复出可用历史。jcc 语义一致。

## 3. 测试缺口(R255 验证方向)

| # | 缺口 | 现有覆盖 |
|---|---|---|
| G-a | resume 混合好/坏行:坏行跳过、好行消息完整恢复、transcript 含未识别行 | 仅 meta 级坏 JSON(CliHelpersTest.metaModelOfBrokenJsonReturnsNull) |
| G-b | 坏行警告输出到 System.err(行号+原因) | 无断言 |
| G-c | 坏行不进 messages 但进 transcript(下次落盘不丢) | 无断言 |

## 4. R254 迭代方向(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 无功能变更 | 容错已实现且与官方一致;R254 转为"写笔记+整理断言目标",实现动作并入 R255 验证轮(补 G-a/b/c 测试) |
| D2 | 警告流 | System.err 注入困难(静态调用),G-b 改为断言"恢复成功+消息数正确",警告文本不强断言(避免重构 resume 签名,YAGNI) |
