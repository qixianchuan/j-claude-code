# 第 73 批改进记录：OAuthTrigger 满覆盖

- **日期**：2026-12-25
- **基线**：第 72 批提交 `b3d1ba0`
- **主题**：把 `OAuthTriggerTest` 的模拟浏览器全链路改走三参默认超时重载，补齐 `OAuthTrigger` 最后 6 条指令。

## 背景

第 72 批新增的中断用例覆盖了三参默认重载的异常路径，但 `OAuthTrigger.java` 第 59 行 `return run(..., DEFAULT_TIMEOUT_MS)` 的**正常返回**探针仍未命中，类指令覆盖停在 61/67（91.0%）。原因是中断用例在等待回调时抛异常，走不到 `return` 语句的返回探针。

## 改动

- `src/test/java/dev/jclaudecode/mcp/OAuthTriggerTest.java` 的 `runFullChainWithSimulatedBrowserCallback` 改用三参默认重载 `OAuthTrigger.run(url, tokenEndpoint, clientId)`，并加注释说明模拟浏览器立即回调、不会真等 180s；成功回调仍返回同一个 `TokenPair` 断言。
- 既有 `runTimesOutAndThrows`（4 参 20ms 超时）与 `runDefaultOverloadInterruptRestoresFlagAndWraps`（三参默认重载中断包装）保持不动；没有生产代码改动。

## 验证

- 定向 `OAuthTriggerTest`：3 例通过（约 1.1 秒）。
- 完整 Maven 回归：**2917 例（2913 通过 / 4 跳过 / 0 失败 / 0 错误）**，JaCoCo 门禁通过；总指令覆盖 46680/52130≈89.55%。
- `OAuthTrigger`：指令 67/67（100%，原 61/67），分支 2/2（100%）。

## 剩余

- 本批只补齐测试覆盖，不改变生产代码；后续质量项（PIT 存活/TIMED_OUT、用量账本产品决策等）继续按 `docs/OPEN-ITEMS.md` 记录推进。