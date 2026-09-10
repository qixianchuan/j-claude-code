# 310 · 学习:release.sh 端到端演练(R373,round 373)

> 演练轮(2026-09-09)
> 依据:计划 R373 行;scripts/release.sh(R20 工程化,round 270 补 target 阶段校验和)。

---

## 1. dry-run 结果(jar 路径,全程 ~2 分钟)

| 步骤 | 结果 |
|---|---|
| 版本读取 | 0.4.0(来源 pom.xml,单一版本源 ✅) |
| mvn package | shaded jar 构建成功,target/jcc.jar.sha256 生成 ✅ |
| 冒烟 | `java -jar --help` 首行 "jClaudeCode 0.4.0 —— 终端 AI 编程助手(Java)",版本匹配断言 OK ✅ |
| 归档 | dist/jcc-0.4.0/{jcc.jar 5,013,948B(~5.0MB)、README.md、sha256sums.txt} ✅ |
| 校验和复验 | `sha256sum -c sha256sums.txt` → jcc.jar: OK ✅(d1ae1465…33a0) |
| 控制台乱码 | Git Bash 下脚本中文输出 GBK/UTF-8 混排(仅显示问题,产物与逻辑无影响)——**观察项不修**(纯 cosmetic,改动涉及代码页设置得不偿失) |

## 2. 缺口判定

- jar 路径端到端**零缺口**:构建→冒烟→归档→校验和闭环可复现;
- native 路径未演练(R340 已实测打通 43.2MiB,按 notes/308 节律在版本推进轮执行,本轮不重复 30+ 分钟构建);
- dist/ 产物不入库(.gitignore 既有),演练后保留本地供发布参考。

## 3. 结论

- 发布流程就绪:下次版本推进轮(v0.35 触发时)按 notes/308 节律跑 `release.sh native` 即可出正式发布包;
- 耗时基线:jar 路径 ~2 分钟(含测试跳过的 package),native 路径 R340 实测 ~30 分钟。

## 4. 验证

- mvn test 448/0 全绿(package -DskipTests 不影响测试基线)。
