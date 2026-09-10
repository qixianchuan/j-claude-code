# 346 - native 冒烟:构建打通+二进制验证(轮20-21)

> 阶段五轮 1-2。对 notes/344 缺口的最终闭环:环境已补齐(native-image.cmd 出现 + VS2022 BuildTools 含 VC 工具集),三步补齐路径兑现。

## 1. 构建(notes/344 路径逐步兑现)

- 脚本 `build-native.bat`(入库):vcvars64 → 校验 cl.exe → GraalVM JAVA_HOME → `mvn -Pnative -DskipTests package`
- 踩坑三则:
  1. bash→cmd 内联引号传递被转义污染(`'\"C:\...\"'` 被当命令名)——改脚本文件承载
  2. bat 内**中文注释在 GBK 代码页被 cmd 误读**(含空格路径的行被拆断报 `'Files' 不是内部或外部命令`)——脚本必须纯 ASCII
  3. bash 超时会连带杀死进程树(native-image 子进程死于 0xC000013A STATUS_CONTROL_C_EXIT ×2)——最终经 `Invoke-CimMethod Win32_Process Create` 创建**非子进程**才跑完
- 结果:**BUILD SUCCESS**,`target/jcc.exe` 57.4MB(旧 56.5MB,增量=轮 321~340 全部新代码)

## 2. 二进制冒烟(4 项全过)

| 项 | 结果 |
|---|---|
| --version | `jcc 0.4.0` ✅ |
| 启动基准 | 47/50/47ms,与 JAR 时代基线 45-70ms 一致 ✅ |
| headless 一次调用 | stream-json init 事件发出:session_id/model/version/**10 工具全字段**(Bash/Edit/Glob/Grep/Read/RepoMap/ToolSearch/Write/memory/task,含轮 6 memory)✅ |
| 会话落盘 | 转写文件正常创建于 ~/.jcc/projects ✅ |

429 余额未恢复,init 后的模型调用仍走 error 事件通道(notes/343 已验证的路径),不影响冒烟结论。

## 3. 教训

- "缺口已补齐"要靠探测而不是假设:上一轮记录缺口时 bin 里只有 agent,本轮 native-image.cmd 已出现(环境自变)
- Windows 批处理 + 中文注释 = 隐形地雷:cmd 按 ANSI/GBK 读文件,UTF-8 中文注释会把后续行解析搞乱;构建脚本一律纯 ASCII
- bash 工具的超时是**进程树级**的:长构建必须用 WMI/CIM 创建脱离会话的进程,`start`/`Start-Process` 的重定向在 bash→cmd 引号转换下都不可靠
