# 27 · tui 测试策略与补强(方向5)

> 审计时间:2026-09-06
> 目的:tui 包可测性审计(jacoco 基线:tui 73.4%),补缺口、定策略。
> 结论:**分层测试策略 + UiState 缺口已补(6 例)**;Fullscreen 终端 IO 接受为缺口(与 llm 同理)。

---

## 1. 审计结果

| 文件 | 行数 | 性质 | 测试 | 状态 |
|---|---|---|---|---|
| Palette.java | 26 | 纯主题色板 | PaletteTest(41 行,4 例) | ✅ |
| Tui.java | 68 | ANSI 标题/降级判断 | TuiTest(4 例) | ✅ |
| Keys.java | 97 | 按键解码(纯) | KeysTest(12 例) | ✅ |
| Layout.java | 150 | 行缓冲差分渲染(纯) | LayoutTest(9 例) | ✅ |
| UiState.java | 59 | 状态容器(纯) | **(无测试)** | ⚠️ 本轮补 6 例 |
| Fullscreen.java | 482 | 终端 IO + 工作线程 | 无 | 接受(IO 缺口,见 §3) |

## 2. 分层测试策略(沉淀)

| 层 | 判定 | 测试做法 |
|---|---|---|
| 纯逻辑 | 无终端/无 IO(键解码、状态、差分、色板) | 普通单测,全测(现 5 文件 35 例,UiState 补后 6 例) |
| 半 IO | 需终端但不重(渲染一行) | 提取纯函数测(jline 依赖层薄,不模拟终端) |
| 重 IO | Fullscreen(alt-screen/线程/输入流) | 接受缺口;人工真机冒烟 + 降级路径已有 TuiTest 守护 |

**判定标准**:文件里纯函数多 → 一定测;构造函数即拉终端/jline → 不硬测。
与 llm 包 Provider(IO 缺口,jacoco 8.9%)同策略 —— 覆盖率目标是"纯逻辑 100%、
IO 边界尽量薄",不是全包数字游戏。

## 3. Fullscreen 为什么接受缺口(如实记录)

- 482 行:jline 终端层 + 工作线程投递 + 主线程快照渲染 + 权限弹窗协作流;
  真测需要伪终端(PTY),Windows 无易用方案,成本 >> 收益。
- 守护替代:降级矩阵已由 TuiTest(非 tty → 区块 CLI)覆盖;真机冒烟做功能回归。
- 记开放项:若未来引 PTY 测试库(如 jansi 的终端模拟)再补,不做硬承诺。

## 4. 本轮落地

- UiStateTest 6 例:addToolEvent 倒序 + 50 上限、appendBlock 滚底、Block 按行拆分、
  尾随换行保空行、notice/permissionText 状态位。
- 测试基线:tui 纯逻辑测试从 4 文件 29 例 → 5 文件 35 例(+6)。
