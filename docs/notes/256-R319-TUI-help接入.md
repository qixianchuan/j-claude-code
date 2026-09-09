# 256 · 迭代:TUI /help 接入(R319,round 319)

> 闭环轮(2026-09-09)
> 依据:notes/255 D2 设计定案。

---

## 1. 变更

| 文件 | 变更 |
|---|---|
| `Fullscreen.java` | 新增 `helpNotice()` 包私有纯函数(单行命令索引:/quit /help /model /compact /theme /plan /status + README 指引);`slashCommand` 加 `/help` 分支(设 notice + dirty) |
| `HelpNoticeTest.java`(新) | 3 例:全命令名+README 指引、**单行约束**(notice 通道是输入行替换,换行会破坏 Layout 帧不变量)、不泄漏 REPL 专属项(ToolSearch 在 TUI 无意义、/init 按 plan §5 不做) |

- 设计要点:nice 单行通道约束成为测试断言(防未来有人把多行文案塞进 helpNotice);REPL 多行 /help 不动(媒介不同,notes/255 定案不强行单口径)。

## 2. 验证

- 全量 mvn test:424→**427**(+3),0 失败,BUILD SUCCESS。

## 3. 台账

- notes/232 §2"TUI 无 /help"记录项:✅ 闭环(round 319)。
