# 102 · Session meta cwd 校验测试(round 116)

> 测试补充(2026-09-08)
> 目的:补充 metaCwdOf() 的单元测试覆盖(meta 含 cwd 字段/无 cwd/坏 JSON)。
> 输入:CliHelpersTest 审计——已有 metaFor/metaModelOf 测试,缺 metaCwdOf。

---

## 1. 现状审计

| 测试 | 覆盖 |
|---|---|
| metaForContainsProviderAndModel | metaFor 含 provider/model/type(无 cwd 断言) |
| metaModelOfReadsModelFromMeta | 有 meta 读 model |
| metaModelOfBlankMetaReturnsNull | 无 meta 返回 null |
| metaModelOfBrokenJsonReturnsNull | 坏 JSON 返回 null |
| metaCwdOf | **缺口**——R94 引入的 cwd 字段未单测 |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | metaFor 断言 | metaForContainsProviderAndModel 追加 `contains("cwd")` |
| D2 | 新测试 | metaCwdOf 读取含 cwd 的 meta;无 cwd/坏 JSON 返回 null |
| D3 | 实现 | 复用 metaModelOf 的 resume 模式(写 meta 行→resume→读取) |
