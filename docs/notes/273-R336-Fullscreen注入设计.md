# 273 · 学习:Fullscreen 终端依赖面盘点(G48/G26 解阻设计,R336,round 336)

> 学习轮(2026-09-09)
> 依据:计划 R336 行;notes/272 候选"Fullscreen 可注入化"。

---

## 1. 终端依赖面盘点

| 位置 | 依赖 | 可测试性影响 |
|---|---|---|
| 构造器(L113) | 纯字段赋值,零终端依赖 | ✅ 本身无阻碍 |
| `loop()`(L172)| `TerminalBuilder.builder().system(true).dumb(false).build()`——真实终端必需 | ⚠️ 唯一硬阻塞点 |
| `loop()` 后续 | enterRawMode/savedAttributes/reader() | 随 Terminal 注入即解 |
| `supported()` | System.console() + Tui.enabled() + JCC_TUI | 入口守卫,不影响分支测试 |

## 2. 注入缝隙设计(定案)

- **方案**:构造器加包私有重载 `Fullscreen(..., Terminal terminal)`,`loop()` 开头改"terminal 为 null 才 build 系统终端"——生产路径行为不变,测试路径注入 jline dumb 终端(`TerminalBuilder.dumb(true)`,非 system,不碰真实 tty);
- **否决**:抽 Reader 接口(改动面大,Keys.read 依赖 NonBlockingReader 类型,收益不值);抽事件循环 lambda(过度设计);
- **测试驱动路径**:`app` 构造后经 handle/submit 包私有方法直接驱动(ENTER + "/help" 文本 → state.notice 断言),无需真实按键流。

## 3. R337/R338 动作清单

- R337:构造器重载 + loop() 条件构建(现有 431 用例必须全绿);
- R338:HelpNoticeBranchTest/StatusBranchTest——注入 dumb 终端,断言 /help 分支 notice 赋值 + /status 分支 notice 赋值(+dirty);预计 +2~4 用例。

## 4. 验证

- mvn test 431/0 全绿(纯学习轮)。
