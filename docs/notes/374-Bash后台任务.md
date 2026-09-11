# 374 - Bash 后台任务(轮 R437,阶段十 G59)

> 学自 Claude Code 的 run_in_background。动机:跑一轮测试/构建要几分钟,
> 同步执行会堵死整轮对话;子代理能绕但成本高(独立会话+只读工具集)。

## 1. 落地面

| 组件 | 职责 |
|---|---|
| BashTool | `input.background:true` → 不进超时/汇流机器,立即返回任务号+日志路径;spec 补 background 参数与描述 |
| `tool.BackgroundTasks`(新) | 登记簿:`.jclaudecode/tasks/NNNN/`(meta.json:command/pid/startedAt + output.log);`start` 启动并登记,`list` 新→旧清单(经 ProcessHandle 判运行中/已结束);50 个滚动清理 |

## 2. 设计口径

- **输出合并重定向到文件**(`redirectErrorStream(true)` + `Redirect.to(log)`):
  不开汇流线程,零死锁风险;后台日志读一份就够
- **不捕获退出码(v1,记录在案)**:等退出码=等进程,违背后台本意;
  成败由日志内容判断。用户要强杀看 /tasks 里的 pid
- **不受 timeout 约束**:后台的意义就是"长时间运行";timeout 参数与后台互斥(后台忽略)
- **模型闭环**:工具结果即告"任务号+日志路径+怎么查"——模型稍后 Read 日志,
  或把 /tasks 输出转述给用户;不需要新增模型工具(工具总数不变)
- **/tasks 双端**:REPL 多行全量;TUI 单行(首行+运行中计数)

## 3. 验收

- BackgroundBashTest 3 例:立即返回+日志异步落盘(echo 跨平台)/清单含命令、
  状态二选一、日志路径/空清单提示
- 实测教训:Windows 下后台进程握着日志句柄,测试过早结束会让 @TempDir 清理失败——
  测试先等日志内容再留缓冲(实现无碍,纯测试时序)
