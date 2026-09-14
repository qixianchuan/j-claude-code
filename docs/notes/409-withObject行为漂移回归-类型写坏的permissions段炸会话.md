# 409 — withObject 行为漂移回归:类型写坏的 permissions 段炸会话(R501)

> R494-499 复盘(外审补充轮)抓到的唯一真问题。R498 把 `saveProjectAllow` 里的
> 手写强转换成 `withObject/withArray`,注释声称"语义与原先完全一致"——
> 用项目同款 Jackson 2.17.2 写探针实测,**不成立**。

## 1. 漂移在哪

四种输入形态的实测(Jackson 2.17.2,`ObjectNode.withObject(String)`,
默认 `OverwriteMode.NULLS`):

| 现值形态 | 旧实现(has+isObject?用:putObject) | withObject 实测 |
|---|---|---|
| 不存在 | 新建对象 | 一致 ✓ |
| 已是对象 | 复用 | 一致 ✓ |
| **字符串等非对象** | **静默替换** | **抛 UnsupportedOperationException** ✗ |
| null | 替换 | 一致 ✓ |

也就是说只有"现值类型写坏"这一种形态漂移——但恰好是**从能用变成崩溃**的方向:
`approveWithMemory`(AgentLoop)只 `catch (IOException)`,
`UnsupportedOperationException` 是未检查异常,直接穿透 → 用户在
settings.json 的 `permissions` 段被写坏(手改/别的工具写入)时按"永久允许(p)",
整个会话炸掉;旧版则静默替换、规则正常落地。

`withArray` 同理(allow 现值是对象形态时)。

## 2. 修法

恢复旧语义,用 instanceof 模式匹配代替强转(同样满足 -Xlint:all 零告警):

```java
JsonNode existingPerms = root.get("permissions");
ObjectNode perms = existingPerms instanceof ObjectNode o ? o : root.putObject("permissions");
JsonNode existingAllow = perms.get("allow");
ArrayNode allow = existingAllow instanceof ArrayNode a ? a : perms.putArray("allow");
```

`putObject/putArray` 对已存在的现值是替换语义,与 R498 之前的口径逐字节一致。
javadoc 同步写明"段类型写坏时替换该段,不得抛异常"的契约。

## 3. 教训(为什么 review 要跑探针)

- "换掉强转"这类**声称等价的重构**,等价性必须实测——四个形态里三个一致、
  一个抛异常,注释里那句"完全一致"恰好错在唯一不一致的那个上;
- `UnsupportedOperationException` 这类未检查异常不吃调用点的
  `catch (IOException)` 兜底,升级路径全靠裸奔;
- 守护测试钉住两种写坏形态(permissions 字符串 / allow 对象)+ 段外键保留
  (用 readTree 断言而非字符串 contains——pretty printer 的冒号带空格,
  首跑又抓到一次测试自身的断言失误)。

## 4. 验证

- `mvn test`:**914 例 0 失败**(913 基线 +1 守护测试,2 skipped)
- `saveProjectAllowReplacesTypeMismatchedSections`:两种写坏形态正常落规则、
  段外键 `model` 原样保留
- 全仓已无其它 `withObject/withArray` 用点(grep 核过)
