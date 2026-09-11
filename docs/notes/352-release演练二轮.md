# 352 - release 演练二轮:全新命令面复核(轮27)

> 阶段六轮 3。notes/349 候选 3。对 notes/310 演练口径的二轮执行——本轮新增 57.4MB native 产物与轮 320~351 全部新能力的复核维度。

## 1. jar 路径(release.sh 端到端,~1 分钟)

| 步骤 | 结果 |
|---|---|
| 版本读取 | 0.4.0(pom.xml 单一版本源)✅ |
| mvn package | shaded jar 构建成功,sha256 生成 ✅ |
| 冒烟 | 首行 "jClaudeCode 0.4.0 —— 终端 AI 编程助手(Java)",版本匹配 OK ✅ |
| 归档 | dist/jcc-0.4.0/{jcc.jar 5,107,362B(~5.1MB,上轮 5,013,948B,增量=新能力代码)、README.md、sha256sums.txt} ✅ |
| 校验和复验 | `sha256sum -c` → jcc.jar: OK ✅ |
| headless 协议 | `--output-format stream-json` 下 init 事件先于 error 事件发出(429 走协议通道)——新命令面下协议面无回归 ✅ |
| 控制台乱码 | 仍为 Git Bash GBK/UTF-8 混排(仅显示问题)——维持 notes/310 "观察项不修" 判定 |

## 2. native 产物(本轮新增维度)

- target/jcc.exe:57,409,536B(57.4MB),sha256 `777fe298f6df…`,--version → `jcc 0.4.0` ✅
- 构建脚本 build-native.bat 已入库(notes/346),native 路径从"手工三步"变成"一条脚本"

## 3. 结论

- 发布流程就绪度与 notes/310 一致且更强:jar 路径零缺口可复现,native 路径已脚本化
- 版本推进触发条件(v0.35)未到,本轮只演练不出正式发布包;dist/ 产物照旧不入库
- 测试基线:611 绿(2 skipped)

## 4. 教训

演练的增量维度要跟着产物走:一轮演练只有 jar,二轮多了 native exe 就得加"exe 校验和+
版本断言"——检查单是活文档,每次演练都应问"这次多了什么产物/什么能力,检查单跟上了吗"。
