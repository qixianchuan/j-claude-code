# 210 · native jcc.exe 构建+冒烟(R273,round 273)

> 迭代轮(2026-09-09)
> 依据:notes/209 就绪度报告(5/6 就绪)。**round 30 以来首次重建 native 二进制**。

---

## 1. 构建结果

| 项 | 结果 |
|---|---|
| 命令 | `JAVA_HOME=<GraalVM> PATH=<GraalVM>/bin:$PATH mvn -Pnative -DskipTests package` |
| 耗时 | native-image 生成 3m21s(总 3m43s),Peak RSS 2.27GB |
| 产物 | **target/jcc.exe(53.6 MB)**;BUILD SUCCESS EXIT=0 |
| 环境 | GraalVM 21.0.12+7.1 + MSVC 14.44(Windows SDK 项随构建成功一并证实 ✅——notes/209 的唯一 ⚠️ 解除) |

## 2. 冒烟

| 项 | 结果 | 对照 |
|---|---|---|
| `jcc --version` | `jcc 0.4.0` ✅ | G24 pom 版本一致 |
| `jcc --help` | 完整输出(标题+v0.5 亮点) ✅ | — |
| 启动耗时(预热后) | **0.038s** | JAR 基线 291-322ms(notes/196)→ **快约 8 倍**,NFR-2 大幅超额 |
| `-p` 无有效 key | 直达 HTTP 403(网络/鉴权链路通,错误路径可读) ✅ | 403 因环境有 OPENAI 兼容端点配置,非二进制缺陷 |

## 3. 决策

| # | 决策 | 理由 |
|---|---|---|
| D1 | exe 不入 git(target/ 已 gitignore) | 53MB 二进制不入库;重建命令已记录于 notes/209 §3 |
| D2 | G-era 遗留"native 二进制自 round 30 未重建"**闭环** | 阻塞根因是调用方式而非组件缺失(notes/209 §2 修正) |
| D3 | PGO 维持不做 | plan §5;IO 密集收益低,现在启动仅 38ms 更无必要 |

## 4. 影响

- 发布链路:release.sh native 参数现可实际工作(此前 graalvm bin 不可直连)。
- 测试:纯构建轮,mvn test 410/0 维持(构建用 -DskipTests,与 CI 常规路径一致)。
