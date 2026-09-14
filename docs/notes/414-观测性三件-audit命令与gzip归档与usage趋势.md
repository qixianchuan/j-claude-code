# 414 — 观测性三件:/audit 命令、审计 gzip 归档、/usage 近轮趋势(R506)

> 提升规划"近期三层"收官轮。三件都不改裁决与执行主流程,只把"已经在记录的东西"
> 变成用户看得见的。

## 1. /audit 命令(双端共用纯函数)

审计日志 R474 起就在写、R502 起有轮转,但用户只能拿文本编辑器打开看 —— 记录了
却不可查询,等于半个功能。

`handleAudit(arg)`(REPL 直打;TUI 走单行 notice):空 = 最近 20 条;纯数字 N =
最近 N 条(夹 1~200);`ALLOWED/ASK/DENIED` = verdict 过滤;可组合
(`50 denied`)。输出新→旧,含总条数与文件名。

**尾部限量读取**(512KB,RandomAccessFile seek)而非整文件加载 —— 与 R500 对
BackgroundTasks 的口径一致,超大审计文件不会撑爆堆;尾部首行可能截断,
仅影响展示不影响判定(注释如实声明)。

## 2. 审计 gzip 归档

R502 的轮转是平铺改名(.1,REPLACE_EXISTING)—— 保留一代但每代仍是明文全量。
新增开关(属性 `jcc.audit.gzip` > 环境变量 `JCC_AUDIT_GZIP`,与 jcc.home /
webfetch.allowPrivate 同口径):轮转时写 `.1.gz` 并**压缩成功后才删原件**
(任何一步失败走既有 catch:放弃本轮继续追加,下次再试,不丢审计)。
JSONL 文本压缩比高,归档只读,正合 gzip。

## 3. /usage 近轮趋势

UsageTracker 此前只有累计值 —— "成本花在哪"答不上来。加每轮快照
(`TurnUsage(measured, in, out)`,上限 20 条小记录,超出淘汰最旧),
`summary()` 在 ≥3 轮时追加趋势行(近 10 轮,估算轮带 `(e)` 标注):
`近 4 轮输出 tok: 10 · 20(e) · 30(e) · 40(e)`。
不足 3 轮不出行(免噪音);实测/估算混排时估算轮的标注让口径不失真。

## 4. 测试(+6,共 928 例全绿)

- `CliAuditCommandTest`(新,4 例):默认 20 条新→旧、条数+verdict 过滤+组合、
  未知参数可读报错、缺文件友好提示、8000 条大文件下尾部窗口生效;
- `PermissionGateAuditTest` +1:gzip 归档产生 `.1.gz`、不再有平铺 `.1`、
  解压回完整 JSONL、主文件回阈值;
- `UsageTrackerTest` +1:≥3 轮出趋势行、`(e)` 标注、估算轮数口径不变、
  不足 3 轮不出行。

## 5. 规划进度

近期三层全部收官(R504 可见性/加固、R505 Bash 可中断、R506 观测性)。
中期待启动:SSRF 收口(钉 IP)、/mcp 面板、CI 门禁、PiTest、会话存储演进。
