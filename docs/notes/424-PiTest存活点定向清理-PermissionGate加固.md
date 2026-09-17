# 424 - PiTest 存活点定向清理:PermissionGate 加固 + IdleGuard 裕度(R516)

> 提升规划:R515 基线(强度 66%)的第一轮定向清理。方法:解析
> `target/pit-reports/mutations.xml` 的 SURVIVED 明细 → 按类分桶 → 对安全关键类
> 逐个存活点写判别性用例 → 复测验证击杀。

## 1. PermissionGate 存活点击杀(+7 判别用例,`PermissionGateSurvivorTest`)

| 存活点 | 判别用例 | 为什么它重要 |
|---|---|---|
| isReadOnlyCommand null / 空白守卫(585/589) | `isReadOnlyCommand(null)` / `("   ")` → false | 防御性守卫没人断言 |
| isAllowedByAllowRules 非 Bash 分支(480) | 路径含 `;` 的 Read 规则整串匹配 → ALLOWED | 分号是合法路径字符;被复合命令语义误拆段会落 ASK |
| 同上 null 主值分支(482) | 裸工具规则 `Bash` + null 主值 → ALLOWED | 替换变异会 NPE |
| matchRule 规则工具名前缀(674) | `Edit(/tmp/secret)` 规则 + Read 同路径 → ASK | **前缀不校验 = 跨工具放行**,安全语义 |
| matchRule null 主值(677) | 带参数规则 + null 主值 → ASK | "拿不到操作内容就不确认放行"契约 |
| matchRule null/空白规则跳过(665) | null 规则 + 合法规则共存 → ALLOWED | 手写 settings.json 的容错 |
| mode() 访问器(return null 存活) | setMode 三态断言 | 状态行/面板拿到的模式没人验证过 |

审计轮转字节级边界(+2 用例):恰在阈值上不轮转(370)、属性 "0" 非法回退默认
不轮转(356)。

## 2. 增量(复测对照 R515 基线)

| 指标 | R515 基线 | R516 复测 |
|---|---|---|
| 生成变异 | 1933 | 1933 |
| 杀死 | 1100 | **1111(+11,目标存活点全数击杀)** |
| 无覆盖变异 | 258 | 254(新用例顺带覆盖 4 处盲区) |
| 测试强度 | 66% | 66%(四舍五入;精确值 +0.7pp) |

强度只涨 0.7pp 是因为存活池被 AgentLoop(80)/ChangeDiff(46)/Session(45) 等大户口占据 ——
它们是后续轮次的候选(ChangeDiff 46 个存活且测试最薄,排最前)。

## 3. 等价变异(如实记录,不追杀)

- `matchRule` 的 `paren < 0` 边界:`paren==0` 时两条路径结果恒同;
- `gzipArchiveEnabled` 的环境变量分支:进程内无法注入 env,属性路径已测;
- `isAllowedByAllowRules` 493(单段/复合分支合流点):对无连接符命令两分支语义恒同。

## 4. 顺带:IdleGuard 负载性 flake 加固

全量跑中被另一会话的重负载诱出 `doesNotTouchActiveStream` 的"活跃流被误杀"
(120ms 滴流 vs 1200ms 阈值,10 倍裕度不够)。滴流改 100ms / 阈值 5s(50 倍裕度),
断言语义不变。单跑复测 4/4 绿。

## 5. 同仓多会话纪律(再确认)

本轮全量跑再次被另一线的 `TempFailTest`(故意失败、验证门禁用、git 排除)打断 ——
我的验证统一加 `-Dtest=!TempFailTest` 排除,**不动对方的文件**。
