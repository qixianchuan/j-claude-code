# 410 — 候选池清零三连:工具相位 ESC 取消、WebFetch SSRF 边界、审计轮转(R502)

> 外审报告的候选池最后三件一次清掉。三件都不是"错",是"防线缺口"——
> 分别对应可观测性(取消)、攻击面(SSRF)、运维卫生(轮转)。

## 1. 工具相位的 ESC 取消(协作式)

**缺口**:`cancelCurrentTurn` 只被 provider 流逐帧检查,工具执行阶段(executeBatch)
没有任何取消检查——长批工具期间按 ESC,UI 提示"等待流中断"但流阶段根本没开始,只能干等。

**修法**:工具边界检查 + 槽位回填,三层:
- **串行循环顶部**:取消后 `break` —— 不再发起新 preflight(尤其不再弹 ask 交互)与执行;
- **并行阶段**:提交循环与收割循环各加检查点 —— 取消后不再提交新任务、停止等待;
  finally 的 `shutdownBounded` 本就 `shutdownNow`,在跑的只读工具被中断
  (它们无跨调用状态,中断安全 —— 与串行写工具的关键区别);
- **槽位回填**:tool_use/tool_result 配对必须完整(否则下一轮请求 API 400、会话永久卡死),
  未执行槽位填"本轮已取消(ESC),该工具未执行",已执行的真实结果原样保留。

runOnce 在结果落盘后检查 `cancelRequested`,以 `finishTurn(reason="cancelled")` 收尾 ——
与 provider 相位的 `finishCancelledTurn` 同口径:**取消不是错误**,不抛异常、不计失败。
检查在同一循环体内,不会被下一轮顶部的 `cancelRequested=false` 抢先清掉。

**如实声明的边界**:执行中的单个串行调用不打断(Write/Edit/Bash 半途中断会留脏状态或
孤儿子进程,风险大于收益)——单个挂死工具仍会等它自己的超时。协作式取消,不是强杀。

## 2. WebFetch SSRF 边界

**缺口**:WebFetch 可抓任意 http/https,内网地址(云元数据端点 169.254.169.254、
本机服务)只靠权限确认兜底;且生产 client 是 `followRedirects(NORMAL)` ——
公网 30x 跳内网可绕过任何发送前检查。

**修法**(默认拒绝 + 显式放行 + 逐跳复检):
- 发送前解析目标主机的**全部**地址,任一落在受限网段即拒绝:环回(127/8、::1)、
  链路本地(169.254/16、fe80::/10)、站点内(10/8、172.16/12、192.168/16)、
  未指定(0.0.0.0)、IPv6 唯一本地(fc00::/7)、CGNAT(100.64/10);
- `followRedirects(NORMAL)` → `NEVER` + 工具内手动跟随(上限 5 跳),
  **每一跳重新过地址校验**与 scheme 白名单;
- 放行开关:系统属性 `jcc.webfetch.allowPrivate=1` > 环境变量
  `JCC_WEBFETCH_ALLOW_PRIVATE=1`(内网企业 wiki 的正路),与 jcc.home 的
  "属性 > 环境变量"同口径;错误信息点名开关,不让用户猜。

**如实声明边界**:校验的是 DNS 解析结果,连接时 HttpClient 再次解析,DNS rebinding
的窄窗口依然存在 —— 挡的是"直连内网/元数据端点"的常见形态,不声称完备。

## 3. 审计日志软上限轮转

**缺口**:audit.jsonl 默认开启、只追加、无上限 —— 长期使用无限膨胀。

**修法**:5MB 软上限(`jcc.audit.maxBytes` 系统属性可覆盖,非法值回退默认);
超限改名保留一代(`audit.jsonl.1`,REPLACE_EXISTING,磁盘占用上限 ≈ 2×阈值);
轮转失败(Windows 上文件被并发打开等)**不丢审计**:放弃本轮继续追加,下次再试。
检查+改名+追加整体走实例锁串行化(防并发轮转互踩;审计频率 = 每工具调用一次,无争用)。

## 4. 测试(+5,共 919 例全绿)

- `AgentLoopToolPhaseCancelTest`:两个串行工具,第一个 invoke 里取消 ——
  第二个不再执行、停因 "cancelled"、第二轮推理不发生、配对完整、已产出结果保留;
- `WebFetchToolTest`:+3 —— 默认拒绝环回(错误点名放行开关)、默认拒绝元数据端点
  (字面量 IP 离线可测)、/jump 靶点验证手动重定向跟随;既有用例经
  `jcc.webfetch.allowPrivate=1` 放行本地服务器;
- `PermissionGateAuditTest`:40 条写爆 1200 字节阈值 → 轮转出 .1、主文件回到阈值附近。

## 5. 候选池状态

清零。全量测试 919 例 0 失败(914 基线 +5,2 skipped)。
