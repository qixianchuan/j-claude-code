# 43 · PermissionGate 正则规则学习(round 42 计划)

> 学习记录(2026-09-07)
> 目的:给 deny/allow 规则加正则匹配能力(B 级待办)。
> 输入:PermissionGate.java matchRule() 实现审计(L278-305)。

---

## 1. 现状审计(matchRule L278-305)

| 规则形态 | 匹配语义 |
|---|---|
| `Bash`(无括号) | toolName 完全相等 |
| `Bash(git commit*)` | toolName 相等 + 主值前缀匹配(`*` 结尾) |
| `Bash(git commit)` | toolName 相等 + 主值完全相等 |
| 畸形(缺右括号) | 不匹配(审查 round 28 修复:StringIndexOutOfBounds 防护) |

**局限**:
- 只有"完全相等"和"前缀匹配"两种;无法表达"中间匹配"、"多选"、"排除"。
- 例:用户想禁止 `git push` 到 main,但允许其他分支——当前只能 `Bash(git push*)` 全禁,无法细分。
- 想禁止 `rm -rf <任意路径>` 需要正则,当前做不到。

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 正则语法 | 规则主值部分以 `/` 开头且以 `/` 结尾 → 视为正则: `Bash(/^git push.*main/)`;普通规则原语义不变(向后兼容) |
| D2 | 编译失败处理 | 非法正则(用户手误)→ 该规则不匹配(不崩,同缺右括号防护),打印一次警告 |
| D3 | 正则范围 | 只对主值(primaryValue)做正则,不对 toolName(工具名匹配保持相等) |
| D4 | 实现位置 | matchRule 内 spec 分支:startsWith("/*") 且 endsWith("/") → Pattern.matches;否则走现有 prefix/equals |
| D5 | 测试 | 正则命中/不命中;非法正则不崩;普通规则不受影响;前缀/相等规则不回归 |
