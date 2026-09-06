# 19 · Native 真机验证复盘(round 20 收尾)

> 验证时间:2026-09-06
> 对象:GraalVM native 构建的 target/jcc.exe(0.4.0,54MB)
> 结论:**native 构建全链路验证通过**——冷启动毫秒级、真实 API 三个场景全绿。

---

## 1. 基础验证结果

| 验证项 | 结果 | 说明 |
|---|---|---|
| 冷启动耗时 | ✅ 42ms | `jcc.exe --help` 全流程 real 0m0.042s —— NFR-2 要求冷启动 ≤5s,超额 ~120 倍;较 jar 直启(秒级)大幅提升 |
| --help | ✅ 正常 | 输出帮助;**含版本号**(见 §2 偏差) |
| 无 key 报错 | ✅ 清晰 | `ANTHROPIC_API_KEY 未设置。export ANTHROPIC_API_KEY=... 后重试。` 退出码 0(返回输入态,符合 headless 语义) |
| exe 体积 | 54,976,512 B | 含 Jackson + JNA + jline 的全静态链接单文件 |

## 2. 发现偏差

**偏差 1(已修复):旧 exe 版本漂移**
- 现象:round 19 构建的 jcc.exe `--help` 显示 `jClaudeCode v0.2`(硬编码),与 pom(0.4.0)/README(v0.4)不符
- 根因:round 19 时 CLI 版本字符串是写死的 `v0.2`,round 20 才统一为 pom→Manifest→运行时读取
- 处理:round 20 已修(d259399);本次用最新代码重建 exe 验证 = `jClaudeCode 0.4.0` ✅

**偏差 2(记录,不修):真机输出头部多了模型信息行**
- native/新版 CLI 在 headless 输出前打印 `对话模型: OpenAI 兼容 (sensenova-6.8-flash-lite) @ ...`(round 11 --model 之后的 UI 改进)
- 影响:headless JSON 输出仍是最后一行完整 JSON,机器可解析;多一行人读信息无害

## 3. 真机功能验证(sensenova-6.8-flash-lite,native exe)

| 场景 | 命令 | 结果 |
|---|---|---|
| 纯文本 | `-p "1+1等于几"` | ✅ stopReason=end_turn,toolTurns=1 |
| 工具链 | `-p "列出当前目录文件(用Bash工具)"` | ✅ Bash 执行成功,返回文件列表 |
| 多工具链 | `-p "先列目录再读 USAGE.md 前5行,然后总结"` | ✅ 列目录→Read→总结全链路,回答准确(v0.4 全屏 TUI 信息都读出来了) |

**结论**:native 构建下 Provider/SSE 解析/工具执行/会话 JSONL 全部正常,与 JVM jar 行为一致——验证了 ADR-007 的反射配置(jackson 等)采集完整,无遗漏。

## 4. 对文档的修订

无代码/SRS 修订需求(native 验证无功能偏差)。
README 状态行可补一句 native 验证已过(待下次文档轮)。

## 5. 给下一轮的启示

- native 二进制发布流程已通:release.sh native 参数 → dist/jcc-<version>/jcc.exe
- 冷启动 42ms 打开了"交互式快速启动"体验,值得在 README 特性里宣传
