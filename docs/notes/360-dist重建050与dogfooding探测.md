# 360 - dist 重建 0.5.0 + dogfooding 第五次探测(轮36-37)

> 阶段九轮 1-2。notes/359 未决项前两条,均由用户指定执行。

## 1. dist 重建 0.5.0(正式发布产物就绪)

- `release.sh native` 端到端:jar(shaded)→ native exe → 归档 → 校验和,EXIT=0
- **踩坑(新)**:cmd 里调 `bash` 命中 System32 的 WSL bash(报 `/bin/bash No such file`),
  需用 Git Bash 完整路径且把 PortableGit 的 `usr/bin`+`mingw64/bin` 挂进 PATH,
  否则脚本内 dirname/grep/head 全部 command not found——notes/346 的教训(纯 ASCII bat)
  之外新增一条:**cmd→bash 链路必须显式指定 Git Bash 路径,不能裸调 `bash`**
- 产物:`dist/jcc-0.5.0/{jcc.jar 5,107,396B, jcc.exe 57,425,920B, README.md, sha256sums.txt}`
- 校验链:`sha256sum -c` → jar OK + exe OK;日志 `OK:jar 版本匹配 0.5.0`
- 版本语义闭环:**pom = Cli.VERSION = dist = 0.5.0**(notes/358 的差异消除)

## 2. dogfooding 第五次探测

- 429 仍未恢复(suspended due to insufficient balance,连续五阶段悬置)——按任务定义
  "恢复则验",未恢复即终止本分支,零成本退出
- 未做任何冒烟(遵循用户此前指示:构建产物不跑冒烟,只做校验和与日志断言)

## 3. 教训

未决项的执行成本要如实预估:dist 重建标称"约 3 分钟",实际因 cmd→bash 环境链多踩一坑;
但坑一次入库(build 命令模板),下次就是真 3 分钟。
