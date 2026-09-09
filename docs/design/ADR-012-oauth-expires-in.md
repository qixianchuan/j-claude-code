# ADR-012: OAuth expires_in 缺省语义与小 expires_in 刷新保护

> 状态:已接受 · 2026-09-09(round 245)
> 依据:notes/188(RFC 6749 §1.5/§6、RFC 9700 §6.1/§6.2)、notes/157(OAuthTokenManager)

## 背景

OAuthTokenManager(round 200)以 `expires_in - 60s` 为余量做过期前主动刷新;
OAuthFlow 在 token 响应缺 `expires_in` 字段时默认 3600(`asInt(3600)`)。
对照 RFC 9700 §6.1.2 发现两处语义偏差:
1. **F1**:RFC 9700 §6.1.2 规定 expires_in 缺省(omitted)= **无限期**(indefinite validity),
   且客户端不得假设字段每次都在。默认 3600 会把无限期 token 误判为 1 小时过期,
   导致对长寿命 token 的多余 refresh。
2. **F2**:expires_in 可任意小(如 30s)。固定 60s 余量在 expires_in≤60 时
   `expiresAt ≤ now`,getBearerToken 每次调用都触发 refresh → 刷新风暴;
   若 refresh 又返回小 expires_in,呈死循环倾向。

## 决策

1. **F1**:exchangeCode/refreshToken 的 expires_in 解析改为 `asInt(0)`——
   缺省 → 哨兵值 0,语义 = 无限期(RFC 9700 §6.1.2)。
2. **F2**:applyToken 对 expires_in:
   - `<= 0`(无限期)→ `expiresAt = Long.MAX_VALUE`,永不过期,不主动刷新;
   - 正常值 → 余量 `margin = min(60, expires_in / 2)`,保证 expiresAt > now
     (expires_in=10s 时余量 5s,仍有 5s 有效窗口,无刷新风暴)。
3. **不变**:refresh 收到错误(HTTP 非 200/invalid_grant)→ invalidate + 抛 IOException
   提示重新授权(RFC 9700 §6.2,已符合)。

## 备选与理由

- 维持 `asInt(3600)`:实现最简单,但把"未知"当成"1 小时"是捏造语义,
  对发长寿命 token 的 AS(常见于企业 IdP)产生周期性无谓 refresh 流量。
- 固定余量改为可配置(env):当前无真实场景需求,YAGNI;margin 公式已消除风暴。

## 后果

- 无限期 token 不再被刷新(减少网络流量与 AS 压力)。
- 小 expires_in 场景安全(窗口 = expires_in/2)。
- 现有测试显式传 expires_in 的语义不变;依赖"缺省=3600"的测试需更新(R246)。
