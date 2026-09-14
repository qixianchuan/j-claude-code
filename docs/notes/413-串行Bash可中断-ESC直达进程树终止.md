# 413 — 串行 Bash 可中断:ESC 直达进程树终止(R505)

> 提升规划"近期三层"第二轮。R502 的边界取消留下最后一块:执行中的单个挂死 Bash
> 仍要等它自己的超时 —— 本轮把"Bash 可中断"补齐,协作式取消闭环。

## 1. 旧链路的两个问题

ESC 在 Bash 运行中按下时:
1. `cancelCurrentTurn` 只置标志,`executeBatch` 无检查点感知 —— 界面提示"等待流中断"
   但流阶段早已结束,**只能干等命令跑完**;
2. 即便(经由某种路径)中断到达 `waitFor`,`InterruptedException` 直接上抛:
   `killProcessTree` 永远执行不到,**命令进程树继续在后台裸奔**(30s 的 ping 会
   ping 完全程),上层还把整批已产出的结果按"被中断"丢弃。

## 2. 修法:三层管道

- **投递**:`AgentLoop` 新增 `toolPhaseThread`(executeBatch 进入登记/退出清空),
  `cancelCurrentTurn` 在工具相位时额外 `interrupt()` 执行线程 —— 可中断点
  (Bash waitFor、并行收割 future.get)立即感知;文件 IO 类工具不响应中断,
  由既有边界检查收口;
- **响应**:`BashTool` 捕获 waitFor 的 `InterruptedException` → 级联杀树
  (与超时同口径 taskkill /T /F)→ 有界汇流 → 返回可读取消结果
  (`[已取消] 命令被用户中断(ESC),进程树已终止`)。**不保留中断标记**:
  取消语义由 loop 的 `cancelRequested` 接管,保留会让 runOnce 顶部的
  isInterrupted 检查把下一轮误判成"用户中断";
- **消费**:executeBatch 各取消检查点与 runOnce 取消收尾处统一
  `Thread.interrupted()` 消费标记;并行收割的 `future.get` 被打断时,
  若是 ESC 所致走取消收口(在跑的并行工具由 shutdownNow 中断),真中断仍走
  既有上抛路径 —— 两条语义严格分账。

## 3. 测试(+2,共 922 例全绿)

- `BashInterruptTest`:真实 Bash(`ping -n 30`)运行 500ms 后打断 ——
  3.1s 返回(而非等满 30s)、含 `[已取消]`、中断标记已消费、invoke 不抛;
- `AgentLoopToolPhaseCancelTest.escInterruptsRunningSerialToolAndFinishesCancelled`:
  独立线程 300ms 后 ESC → 阻塞中的模拟 Bash 被唤醒、后续工具不执行、
  停因 cancelled、第二轮推理不发生、**调用线程中断标记不泄漏**。
  (首跑踩到一个测试自身失误:模拟器没像真实 BashTool 那样捕获中断,
  走了 invokeTool 的"工具执行被中断"拦截分支 —— 恰好验证了两条分支可区分。)

## 4. 边界(如实声明)

- Edit/Write 等文件 IO 工具不响应中断(锁内/非可中断点),由边界检查收口 ——
  半途强断会留脏状态,风险大于收益;
- task 子代理运行期间:子循环的流不响应主循环中断(套接字读不可中断),
  其内部取消依赖子循环自身的检查点 —— 主循环 ESC 对子代理是"边界生效"。
