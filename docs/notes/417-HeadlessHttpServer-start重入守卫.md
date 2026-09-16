# notes/417 — HeadlessHttpServer.start() 重入守卫(R510)

日期:2026-09-16 · 来源:对 R509(5522c86)提交后的复审

## 背景

R509 把虚拟线程池提升为字段并在 `stop()` 里 `shutdownNow()`,修掉了"反复
start/stop 泄漏线程池"。但复审发现同款泄漏还剩一个入口:**`start()` 不防重入**。

## 问题

`start()` 直接给 `server`/`pool` 赋值,没有 `if (server != null)` 保护。若调用方
不经 `stop()` 连续两次 `start()`:

- 旧的 `HttpServer` 字段被覆盖 → 引用丢失,永远无法 `stop()`;
- 旧的虚拟线程池同样被覆盖 → 双双泄漏。

这正是 R509 要修的那类泄漏,换了个马甲(入口在 start 而非 stop)。

## 修复

```java
if (server != null) {
    throw new IllegalStateException("HTTP 服务已在运行(端口 "
            + server.getAddress().getPort() + "),先 stop() 再 start()");
}
```

javadoc 同步补 `@throws` 条目并写明动机。

## 调用方核对

- 唯一生产调用点 `Cli.java:368`:单实例、只 start 一次,不受影响。
- 既有测试均为单实例单 start,不受影响。

## 锁定测试

`HeadlessHttpServerTest.doubleStartRejectedAndOriginalServerStillServes`:

1. 二次 start 必须抛 `IllegalStateException`,且消息含 `stop()`;
2. 原服务不受影响(`/health` 仍 200);
3. `finally` 正常 `stop()` 收口。

## 验证

- 全量 `mvn test`:948 用例 / 0 失败 / 0 错误 / 2 skipped / BUILD SUCCESS
  (基线 947 + 本轮新增 1)。
