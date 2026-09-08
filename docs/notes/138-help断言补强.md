# 138 · /help 断言补强(round 171)

> 测试补充(2026-09-08)
> 目的:补 R169 盘点的 G3/G4 缺口 —— /help ToolSearch 搜索示例 + Bash 超时说明断言。
> 输入:CliHelpersTest.helpPrintsUsage(L82-92)+Cli.help() L874-878/L887-888 审计。

---

## 1. 现状审计

| 缺口 | 现状 |
|---|---|
| G3 | helpPrintsUsage 未断言 "示例: ToolSearch"(R128) |
| G4 | 未断言 Bash 超时说明(R147) |

## 2. 关键发现(首跑失败修正)

| # | 发现 | 决策 |
|---|---|---|
| D1 | G3 断言 | `contains("示例: ToolSearch")` — 直接通过 |
| D2 | **G4 修正** | 首跑失败:`git show 25e3b44` 证实 R147 实际是 /init systemAppend 模板改动,**/help 从未含 "token 预算" 文案**;该说明位于 BashTool 超时提示(notes/82) |
| D3 | 修正断言 | 改为 `contains("JCC_BASH_DEFAULT_TIMEOUT_MS")` —— /help 实际含的 Bash 超时环境变量行 |

## 3. 教训

测试断言前须先验证目标文案确实存在于被测输出;审计轮(如 R147 标记为 "token 预算")与实际提交内容可能错位。
