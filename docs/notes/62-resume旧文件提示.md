# 62 · Session 旧文件提示(round 63)

> 增强记录(2026-09-08)
> 目的:resume 时若 session 文件超过 30 天,提示"该会话较旧"。
> 输入:Cli.resumeSession()审计。

---

## 1. 现状审计

| 维度 | 现状 |
|---|---|
| resume 路径 | 加载历史+显示消息数/压缩次数;不检查文件年龄 |
| 缺口 | 用户 resume 一个 3 个月前的会话时不知道这是旧会话 |

## 2. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 阈值 | 30 天(可 env JCC_SESSION_OLD_DAYS 覆盖) |
| D2 | 提示文案 | `[提示] 该会话较旧(超过 30 天),建议 /compact 或新建会话` |
| D3 | 实现位置 | resumeSession() 内 Session.resume() 之后,检查文件 lastModified |
| D4 | 测试 | 验证旧文件提示/新文件不提示 |
