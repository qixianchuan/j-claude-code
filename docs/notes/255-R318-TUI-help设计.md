# 255 · 学习:TUI /help 设计(R318,round 318)

> 学习轮(2026-09-09)
> 依据:计划 R318 行;notes/232 §2"TUI 无 /help"记录。

---

## 1. 现状机制

- `Fullscreen.slashCommand`(L378)分发 /quit /compact /theme /model /plan /status——**无 /help**;
- 提示文案走 `state.notice`,但 Layout.compose(L265-273)把 notice 渲染为**单行输入行替换**(truncate 到宽度),多行面板塞不进;
- REPL /help(Cli L929-937)是 8 行多行输出——直接搬会破坏 TUI 帧不变量(行数恒等于 height)。

## 2. 设计取舍(定案)

| 方案 | 评估 |
|---|---|
| A. notice 多行面板 | ❌ 需改 Layout 渲染机制,影响面大,20 轮计划内不值 |
| B. **单行命令索引**(采纳) | notice 一行:`命令: /quit /model /compact /theme /plan /status — 详见 README 命令表`;零渲染改动,信息够用(全屏模式状态栏已可见,命令少而可枚举) |
| C. 不做 | ❌ notes/232 已认定用户可见性缺口 |

- 语义源:包私有纯函数 `helpNotice()`(便于测试,与 statusNotice/planToggle 同款);REPL 多行 /help 保持不动(两者媒介不同,不强行单口径——Cli L936 ToolSearch 行对 TUI 无意义,TUI 工具经面板可见)。

## 3. R319 动作清单

1. Fullscreen 加 `static String helpNotice()` 纯函数 + slashCommand `/help` 分支(notes/256);
2. HelpNoticeTest 守护:含全部 6 命令名、"README" 指引;slashCommand 分支集成断言;
3. 预计 +2~3 用例(424→427 左右)。

## 4. 验证

- mvn test 424/0 全绿(纯学习轮)。
