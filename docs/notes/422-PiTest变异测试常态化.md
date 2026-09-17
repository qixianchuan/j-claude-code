# 422 - PiTest 变异测试常态化(R515 上)

> 提升规划中期项:"变异验证文化"从手工回退升级为工具化常态。

## 1. 落地形态

- **激活式 Maven profile `pit`**(不挂常态构建——变异运行分钟级):
  `mvn -Ppit test-compile org.pitest:pitest-maven:mutationCoverage`。
- 范围:`tool/loop/session` 三个核心包;覆盖测试取全仓 `dev.jclaudecode.*`
  (其它包的测试也参与覆盖判定)。
- 包装脚本 `scripts/pitest.sh`(JCC_MVN_CMD 或 PATH 解析;产出
  `target/pit-reports/` HTML+XML)。**刻意不挂 pre-push 门禁**——分钟级 × 每次推送不可接受;
  常态化 = 一条命令随时可跑 + 基线可对照。

## 2. 接线时踩的两个坑(都实测撞到)

- **PiTest 的 minion 不继承 surefire 的 systemPropertyVariables**:`jcc.home`
  (数据根隔离,R494)在 minion 里缺失 → `TestDataRootIsolationTest` 在
  "无变异计算行覆盖"阶段正确地失败。修法:pom 的 pitest configuration 加
  `<jvmArgs>-Djcc.home=target/test-home</jvmArgs>` 同源传递。
  (这个失败本身就是数据根隔离测试在工作的证据 —— 它挡住了"测试悄悄写真实
  ~/.jcc"的老路。)
- 首跑需联网下载 pitest 构件(maven central 可达;github 被墙不影响)。

## 3. 基线(2026-09-17,tool/loop/session 三包)

| 指标 | 值 |
|---|---|
| 生成变异 | 1922 |
| 杀死 | 1101(**57%**) |
| 无覆盖变异 | 258 |
| 测试强度(覆盖内的杀死率) | **66%** |

基线的意义:后续轮次做"回退修复必须转红"之外,还可以对着
`target/pit-reports` 的存活点定向补断言,把 66% 往上抬。
暂不设硬阈值门禁 —— 先让数字被看见。

## 4. 验证

- 冒烟:PathSafety 单类 → 构件下载 + 插件接线 ✓;
- 全配置跑:BUILD SUCCESS(分钟级);常态 `mvn test` 不受 profile 影响。
