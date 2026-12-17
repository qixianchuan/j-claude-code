# 2026-12-17 批次 33：WebFetchTool 契约与边界补测

> 基线：`c40a55e`（批次 32 后，2772 例 / 2768 通过 / 4 跳过，指令覆盖率 87.1%）→ 本批后 **2789 例（2785 通过 / 4 跳过）**
> 全量 `mvn -B test`：BUILD SUCCESS，JaCoCo 门禁通过，总指令覆盖率 **87.3%**（本地 CSV 42563/48724，分支 76.6%；pre-push 四舍五入差异以推送门禁摘要为准）
> 主源码 114 文件 / 31,151 行；测试 250 文件 / 36,943 行

## 背景

`WebFetchTool` 是出网与 SSRF 敏感工具（默认拒绝环回/内网、逐跳重定向复检、https→http 降级拒绝、响应体 2MB 与空闲看门狗）。批次 32 后其指令覆盖率 77.4%，定向 PIT 仅 53/97 killed（55%）、测试强度 60%、无覆盖 9——重定向边界、实体解码扫描窗口、text/plain 误剥、maxChars 等值边界、allowPrivate 属性值与响应体卡死均无判别断言。

## 本批改动（只新增测试，不改生产代码）

新增 `src/test/java/dev/jclaudecode/tool/WebFetchToolContractTest.java`（17 例，本地 `TestHttpServer` + 真实 `HttpClient` / 包内静态函数，不 mock）：

- **契约与入参**：`spec()` 的 url/maxChars 定义与 readOnly=false；空白 URL 拒绝；无 scheme 报错「(无 scheme)」。
- **内容类型与提取**：`text/plain` 不剥标签/不解码实体且不产标题行；HTML 空白 `<title>` 不输出标题行。
- **重定向与 SSRF**：300 + Location 跟随；400 + Location 不跟随（按 HTTP 错误处理）；重定向循环触发「超过上限(5 跳)」；缺失/空白 Location 报错；重定向到 `file:` 拒绝；无主机名 URL 在未放行私网时拒绝；`allowPrivate` 属性只认 `1`（strip）且缺失时回落 env。
- **读取与截断**：线程已中断时抛「抓取被中断。」并恢复中断标记；200 与 404 响应体写一半卡死均在 250ms 看门狗内抛「抓取中断」；`maxChars` 恰等于输出长度不截断。
- **静态纯函数**：`decodeEntities` 覆盖命名/十进制/十六进制字符引用、越界码点、非法 hex、未知实体、缺分号、10 字符扫描窗口；`isRestrictedAddress` 覆盖 IPv6 ULA `fc00::/7` 起止与 `fe00::1` 不在范围。

## 验证结果

- 定向：`WebFetchToolContractTest` 17/17 通过；
- 全量：**2789 例（2785 通过 / 4 跳过）**，JaCoCo 门禁通过，`-Xlint:all` 0 告警；
- 覆盖率：`WebFetchTool` 77.4% → **92.3%**（752/815，分支 85.0% 108/127）；全仓 87.1% → **87.3%**（分支 76.6%）。
- 定向 PIT（`WebFetchToolTest` + `WebFetchToolContractTest` 等 tool 包测试）：53/97（55%，强度 60%，无覆盖 9）→ **82/97 killed（85%，强度 85%，无覆盖 1）**。

## 残余与未决

- 剩余 14 个存活 / 1 个无覆盖变异：重定向/错误路径 `closeQuietly` 的流关闭副作用不可观测、https→http 降级分支需本地 TLS 夹具（本轮未搭）、`assertPublicHost` 空白主机与 `isRestrictedAddress` 长度等价边界、`decodeEntities` 无 `&`/扫描上界的等价分支。
- 全三包 PIT 基线仍未刷新（旧基线 2026-09-17 保留于 `scripts/pitest.sh` 头部，另记定向复核结果）。
- §2.8 输出槽抽象、LICENSE / Release / CI 仍待后续。