# 145 · native jcc.exe 重建复验(round 183)

> 环境评估(2026-09-08)
> 目的:复验 GraalVM native 构建链路在当前环境是否可重建 jcc.exe。
> 输入:环境检查(JAVA_HOME / GraalVM / target 产物)。

---

## 1. 环境评估结果

| 项 | 结果 |
|---|---|
| JAVA_HOME | `F:\environment\jdk-21.0.12`(标准 JDK,**bin 内无 native-image**) |
| GraalVM | `F:\environment\graalvm-jdk-21_windows-x64_bin` 目录存在 |
| GraalVM bin 可访问性 | `/bin/java` 不可直连(路径结构待解压/确认) |
| target/jcc.exe | **不存在**——round 30 后未重建(round 35~182 改动均未打入) |

## 2. 结论

| # | 决策 | 内容 |
|---|---|---|
| D1 | 延迟重建 | native 二进制非当前验证必需;真机 MCP 验证与关键功能验证仍走 JAR 模式 |
| D2 | 前置条件 | 重建需:GraalVM bin 可用 + VS2022 Build Tools(Windows 链接);两者当前环境未就绪 |
| D3 | 待办记录 | native jcc.exe 重建列入开放待办,等 GraalVM 环境就绪后执行 |
