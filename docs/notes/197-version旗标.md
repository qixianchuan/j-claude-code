# 197 · 迭代:--version 旗标 + 剪裁判定为过早优化(round 257)

> 迭代轮(2026-09-09)
> 依据:notes/196(D1 不做盲目剪裁 / D2 加 --version / D3 基准留档)。

---

## 1. 剪裁判定(核心结论)

实测(notes/196 §1)直跑 --help 92~209ms,远低于 500ms 目标——
**静态初始化剪裁判定为过早优化,不做**。Jackson 各 MAPPER 都在 run() 实际路径上,
剪了也没有可观测收益。

## 2. 代码变更(--version)

| 文件 | 变更 |
|---|---|
| `Cli` | `VERSION = "0.4.0"` 常量(与 pom 同步);parseArgs 加 `-V/--version` → `CliConfig.requestVersion()`;CliConfig 加 `version` 组件(9 参);run() 在 help 分派后加 version 分派:打印 `jcc 0.4.0` 返回 0 |

## 3. 决策要点

| # | 决策 | 理由 |
|---|---|---|
| D1 | 剪裁不做 | 实测达标,无真实慢路径数据(notes/196 D1) |
| D2 | version 用独立字段 | 中途曾想复用 help 信号——不可行:run() 无法区分,会把完整帮助当版本打印;独立 boolean 组件清晰且 CliConfig 是纯数据承载(既有设计) |
| D3 | VERSION 手工同步 pom | Manifest 实现在 jar 打包层(R258 评估);当前单文件直跑场景无 Manifest 可读,手工常量+注释钉住 |
| D4 | 测试 | CliParseArgsTest.versionShortAndLong:-V/--version → version=true 且 help=false |

## 4. 影响面

- CliConfig 9 参对测试无破坏(测试只经 parseArgs 工厂访问)。
- /help 旗标清单是否列 -V 归 R258 验证轮评估。
