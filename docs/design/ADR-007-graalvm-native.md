# ADR-007:GraalVM 原生打包(native-image)

> 状态:已接受 · 2026-09-06
> 关联需求:SRS FR-60(v0.3)、NFR-2(冷启动≤5s)
> 依据:notes/17(GraalVM reference + native-maven-plugin)

## 背景

v0.3 收尾:把 jcc 打成单文件原生二进制,冷启动毫秒级、可分发给无 JDK 的机器。

## 决策

1. **用 native-maven-plugin(native profile)而非手写 native-image 命令**:与 mvn 生命周期整合,
   依赖解析/classpath 由插件接管(jar 从 shade 产物读取)。
2. **镜像配置**:imageName=jcc、mainClass=dev.jclaudecode.Main;buildArgs 固定
   `--no-fallback`(拒绝 JVM 兜底,失败即报错而非悄悄降级)、`--enable-url-protocols=http,https`(HttpClient)、
   `-H:+ReportExceptionStackTraces`(便于现场诊断)。
3. **反射元数据 = agent 实测采集**:用 native-image-agent 跑一遍 JUnit 全量测试,
   把 Jackson 真实触碰的类写进 `src/main/resources/META-INF/native-image/dev.jclaudecode/reflect-config.json`,
   提交入库(可复现、可审计),并加单测守护该 JSON 完好。
4. **构建前提**:GraalVM JDK 21(native-image 随发行版内置);GRAALVM_HOME/JAVA_HOME 指向它后构建。
5. **不做**:PGO/profile、静态 libc 链接、容器镜像(按需再加)。

## 备选与理由
- 外部 reachability-metadata 仓库:`-H:+IncludeAllBuildResources` 之外需要网络拉库,且依赖版本敏感性高;
  项目只依赖 jackson,agent 一条命令即可覆盖 → 不用外部元数据仓库。
- 手写 reflect-config:漏类风险高(sealed record 的编译器生成类)、无法随测试漂移 → 用 agent 生成。

## 后果
- 首次 native 构建较慢(分钟级)与内存占用高由构建机承担;产物交付零依赖。
- Jackson 反射面若有遗漏,由 --no-fallback + ReportExceptionStackTraces 让问题显式暴露(而非启动后崩溃)。
- .mcp.json 的子进程启动、Bash 工具 etc. 均为运行时进程级能力,native 下不受影响(不涉及反射)。