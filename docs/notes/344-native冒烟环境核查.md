# 344 - native 冒烟:环境二次核查(轮18)

> 阶段四轮 3。与 notes/330/341 的"native 冒烟待环境补齐"闭环:本轮做环境复核,结论仍为缺口。

## 1. 环境核查结果(2026-09-11)

| 依赖 | 状态 | 证据 |
|---|---|---|
| native-image 构建器 | **缺失** | `graalvm-jdk-21.0.12+7.1/bin/` 下仅 `native-image-agent.dll`、`native-image-configure.cmd`,无 `native-image.cmd/.exe`;JDK 21 系发行版已无 `gu` 安装器可补装 |
| MSVC 工具链 | **缺失** | `where cl.exe` 无结果——Windows 上 native-image 编译必须链接 MSVC,即使补齐构建器也无法编译 |

**结论**:双重缺口。`mvn -Pnative` 必然失败在环境层,按纪律不空跑,继续记录缺口。

## 2. 补齐路径(供环境具备时执行)

1. 安装含 native-image 的发行版:Oracle GraalVM 完整包或 GraalVM Community(自带 native-image),
   或用 `native-image-configure` 配套的组件机制补装(本发行版不支持)
2. 安装 Visual Studio Build Tools(C++ 工作负载)+ Windows SDK,并在 VS 开发者命令环境中运行 Maven
3. 验证命令:`native-image --version` → `mvn -Pnative package`(profile 已配 graalvm-buildtools)
4. 冒烟点:启动 `target\jclaudecode.exe --version` 与 headless 一次调用;风险点仍只有
   JsonNode 动态类型(既有 reflect-config 先例覆盖),9+ 轮新代码零反射零外部依赖

## 3. 教训

"环境缺则记录缺口"要记录到**可执行的补齐路径**为止——只写"缺 native-image"会让下一次
轮到此事的人重新踩一遍探测;写到"哪个发行版+哪个工作负载+哪条验证命令",补齐才是一次动作。
