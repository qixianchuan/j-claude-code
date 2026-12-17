# 2026-12-17 批次 30：CancellableHttp 直测补齐与变异验证

> 基线：`e4fc99e`（批次 29 后，2751 例 / 2747 通过 / 4 跳过，指令覆盖率 86.6%）→ 本批后 **2762 例（2758 通过 / 4 跳过）**
> 全量 `mvn -B test`：BUILD SUCCESS，JaCoCo 门禁通过，总指令覆盖率 **86.8%**（本地 CSV 42249/48672，分支 75.7%；pre-push 四舍五入差异以推送门禁摘要为准）
> 主源码 114 文件 / 31,108 行；测试 248 文件 / 36,379 行

## 背景

`CancellableHttp`（OPEN-ITEMS §1.2 第 11 批引入）负责「等响应头」窗口的 ESC 取消：`sendAsync` + 50ms 轮询 + `future.cancel(true)`，并处理迟到响应体关闭与真实线程中断。批次 29 后 JaCoCo 显示其指令覆盖率仅 42.0%，且仓库中没有直接测试类——只有 `ProviderCancelWindowTest` 经由两个 Provider 间接触发取消路径；成功等待、轮询、超时/连接失败、异常原因传播、取消/中断竞态下的迟到响应关闭均未直接验证。

## 本批改动

只新增测试，不改生产代码：

新增 `src/test/java/dev/jclaudecode/net/CancellableHttpTest.java`（11 例）：

### 1. 真实 HttpClient + 本地 HttpServer

- 正常 200 返回未读响应体；`cancelled == null` 等价于不轮询取消；
- 响应头 140ms 后才到达：经历至少一次 `TimeoutException` 轮询后仍成功返回；
- `HttpRequest.timeout(120ms)` 原样传播为 `HttpTimeoutException`，有界返回；
- 连接已关闭端口传播 `IOException`；
- 等待响应头期间 `cancelled` 变真：3s 内以 `CancellationException` 收口，且不置线程中断标记（R548 红线）；
- 等待期间真实线程中断：仍抛 `InterruptedException` 且在抛出前恢复中断标记。

### 2. 手写 FakeHttpClient + 延迟 complete 的 CompletableFuture

- `ExecutionException` 原因为 `RuntimeException` / `Error` 时原样抛出；未知受检异常包装为 `IOException("HTTP 请求失败", cause)`；
- 取消竞态失败（`cancel` 返回 false）后迟到响应落到 future：`whenComplete` 回调关闭响应体（`TrackingResponse` 断言 `close()` 被调用）；
- 中断竞态失败后迟到响应同样被关闭。

## 验证结果

- 定向：`CancellableHttpTest` 11/11 通过；
- 全量：**2762 例（2758 通过 / 4 跳过）**，JaCoCo 门禁通过，`-Xlint:all` 0 告警；
- 覆盖率：`CancellableHttp` 指令 **42.0% → 98.9%**（87/88，分支 **100%** 12/12）；全仓指令 86.6% → **86.8%**（分支 75.7%）。
- 定向 PIT：`CancellableHttp` **11/11 mutants detected（9 KILLED + 2 TIMED_OUT；SURVIVED 0、NO_COVERAGE 0，测试强度 100%，行覆盖率 91%）**。

## 残余与未决

- 全三包 PIT 基线未刷新（仍为 2026-09-17 旧数据）；本批只追加定向复核口径到 `scripts/pitest.sh`。
- `CancellableHttp` 剩 1 条指令未覆盖（98.9%）；定向 PIT 已无存活/无覆盖变异，不再为覆盖率数字改写生产代码。
- §2.8 输出槽抽象、LICENSE / Release / CI 仍待后续。