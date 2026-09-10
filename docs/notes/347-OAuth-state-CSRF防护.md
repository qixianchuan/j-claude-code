# 347 - OAuth state CSRF 防护(轮22)

> 阶段五轮 3。对 notes/342 降级项的闭环:state 全链路一次做(授权 URL 发 state + 回调校验)。

## 1. 实现(三处接缝,一端持有)

| 组件 | 改动 |
|---|---|
| OAuthFlow | +`newState()`(32 字节 SecureRandom base64url,与 PKCE verifier 同熵);`authorizeUrl` 加第 5 参 state,授权 URL 带 `&state=`(RFC 6749 §4.1.1) |
| OAuthCallbackServer | +`start(expectedState)` 重载(volatile 登记);handleCallback 校验回调 state 与期望不符→400 且**不完成 codeFuture**(恶意重定向拿不到 code);`extractState` 与 extractCode 同口径(共享 extractParam) |
| OAuthTrigger | 贯穿接线:`state = newState()` → `start(state)` 登记 → `authorizeUrl(..., state)` 带出——两端同源一处持有,无第二份拷贝 |

- `start()` 无参旧签名保留(委托 `start(null)` 不校验),兼容旧调用
- 校验失败文案明确:"state 校验失败,授权请求可能被篡改(CSRF 防护)"

## 2. 测试(+3 用例,606→609)

- OAuthFlowTest:`newStateIsRandomAndUrlSafe`(随机性/长度≥40/base64url 字符集)、authorizeUrl 断言补 `state=`
- OAuthCallbackServerTest:`stateMismatchIsRejected`(evil state→400 且 awaitCode null)、`stateMatchDeliversCode`(原样带回→200 交付)
- OAuthTriggerTest 连带修复:模拟浏览器从授权 URL 解析 state 原样带回——这正是校验生效的连带效应(修复前超时,说明防线真的在工作)

## 3. 教训

回调校验"生效"的第一证据是**既有模拟浏览器测试挂掉**——mock 端没带 state 被拒,
说明防线不是摆设;修 mock 让它走正规流程,等于补了一条"合法浏览器行为"的活文档。
