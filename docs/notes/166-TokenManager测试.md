# 166 · MCP OAuth 测试补充——刷新 token/重授权(round 209)

> 测试补充(2026-09-09)
> 目的:补 R199-R201 新功能的边界测试——TokenManager 刷新失败/无 refresh_token 重授权路径。
> 依据:notes/157(OAuthTokenManager)+notes/166(测试缺口)。

---

## 1. 缺口描述

| 路径 | 现有覆盖 | 缺口 |
|---|---|---|
| TokenManager 持有过期 token | OAuthIntegrationTest.tokenManagerReturnsBearer | ✅ |
| TokenManager 无 token → IOException | 未测试 | **缺口** |
| TokenManager invalidate 后再调 → IOException | 未测试 | **缺口** |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | OAuthTokenManagerTest 新建 | 纯单元测试:无 token 调用→IOException 含"重新授权";invalidate 后→IOException 含"重新授权" |
| D2 | 理由 | 防 TokenManager 关键路径回归 |
