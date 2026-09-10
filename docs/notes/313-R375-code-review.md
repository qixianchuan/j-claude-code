# 313 · Code review:R356~R375 二十轮 diff 深审(R375 段,round 375)

> 审查轮(2026-09-09)
> 依据:任务 #3;code_review 工具在本仓库报 "not a git repository"(既往先例)→ 手动 git diff 深审;范围 554cc7b..HEAD(主题持久化+/clear 全部生产改动)。

---

## 1. 审查范围(生产代码 4 文件,+119/-5)

| 文件 | 改动 | 审查结论 |
|---|---|---|
| Session.java(+17) | reset():三清+flushTranscript | ✅ synchronized 与 add/compact 同锁;meta 行保留由 flushTranscript 结构保证;不可逆性 javadoc 明示 |
| Palette.java(+41) | fromName/from(Path) | ✅ null/缺文件/非法 JSON/无字段/未知值五路回落 fromEnv;hasNonNull 防 null 字段;record 不可变无共享状态 |
| Fullscreen.java(+51) | runAll 接线/persistTheme//clear/helpNotice | ✅ 见下逐项 |
| Cli.java(+15) | /clear 分发/两处文案 | ✅ IOException 捕获不中断 REPL;分发位置在 exit 之后 /model 之前,顺序无冲突 |

## 2. 重点核查项(逐项过)

1. **persistTheme 并发**:TUI 单线程提交(submit),无并发写 settings.json 面;与 PermissionGate 读 settings 的启动时序(先读后写)无交叠——无竞态;
2. **persistTheme 数据保全**:read-modify-write 保留既有 deny/allow/systemAppend;原文件非对象(如数组)→ 丢弃换新对象(可接受:原文件本就非法语义);
3. **/clear 后 UI 一致性**:TUI 消息计数实时取 `session.messages()`(L435/L708),reset 后 notice+dirty 触发重绘,无陈旧视图;
4. **/clear 与 /compact 交互**:clear 清 compactions,之后 /compact 空会话 compact 为无操作语义——无崩溃路径;
5. **主题写入与启动读取的路径一致性**:双端均 `cwd.resolve(".jcc").resolve("settings.json")`,字面相同(重复字符串,观察项不修——两处分属读写端,抽公共常量收益低);
6. **fromName("default")**:命中 defaults 与未知值同路——正确(default 无独立分支是既有 fromEnv 语义);
7. **安全面**:无注入/路径穿越(cwd 内固定相对路径);写入仅 settings.json 一个文件。

## 3. 发现

- **缺陷:0**;**观察项:2**(均不修,理由已记):①cwd/settings.json 路径字面双份(读写端分离,抽常量收益低);②release.sh 控制台中文乱码(cosmetic,notes/310 已记)。

## 4. 结论

- 二十轮生产改动(主题持久化 + /clear + 文案)零缺陷;测试面 +7 用例(446→448)契约覆盖五路回落/reset 语义/8 命令索引。
