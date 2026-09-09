# 189 · 迭代:expires_in 缺省语义修复 + 刷新风暴保护(round 245)

> 迭代轮(2026-09-09)
> 依据:notes/188(F1/F2 偏差)、ADR-012(决策记录)。

---

## 1. 代码变更

| 文件 | 变更 |
|---|---|
| `OAuthFlow.exchangeCode` | `expires_in` 解析 `asInt(3600)` → `asInt(0)`(缺省=哨兵 0=无限期,RFC 9700 §6.1.2) |
| `OAuthFlow.refreshToken` | 同上 |
| `OAuthTokenManager.applyToken` | `expiresInSeconds<=0` → `expiresAt=Long.MAX_VALUE`(永不主动刷新);正常值余量 `min(60, expires_in/2)`(小 expires_in 不产生刷新风暴) |

## 2. 决策要点(详见 ADR-012)

| # | 决策 | 理由 |
|---|---|---|
| D1 | 缺省 expires_in → 0 哨兵 | "未知"≠"1 小时";发长寿命 token 的 AS 不再被周期性无谓 refresh |
| D2 | margin=min(60, expires_in/2) | expires_in=10s → 余量 5s,窗口仍为半周期;固定 60s 在 ≤60s 时 expiresAt≤now → 风暴 |
| D3 | refresh 失败路径不变 | RFC 9700 §6.2 invalid_grant → 清缓存重授权(已符合) |

## 3. 影响面

- 现有测试显式传 expires_in 的语义不变;依赖"缺省=3600"的行为需更新(R246 验证轮)。
- OAuthIntegrationTest 的 mock server 显式返回 expires_in,不受影响。
