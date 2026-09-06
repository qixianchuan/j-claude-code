# 17 · 第十四轮学习:GraalVM 打包(native-image)

> 学习记录(2026-09-06)
> 目的:v0.3 收尾 —— 用 GraalVM native-image 把 jcc 打成单文件二进制,冷启动毫秒级。
> 输入来源:GraalVM 官方 reference-manual / native-maven-plugin 文档(0.10/0.11 版读者笔记)。

---

## 1. native-image 是什么

- **AOT 编译**:构建时把字节码编译为机器码,运行时**无 JIT、无 classpath 加载**
- 副产品:启动毫秒级(jar 直启 ~秒级)、内存占用低、单文件可分发(Windows 为 .exe)
- **代价**:运行时动态行为(反射/资源/代理/JNI)必须在**构建时声明**进配置

## 2. 动态特性与配置(我们的画像)

| 动态特性 | 我们用到? | 处理 |
|---|---|---|
| 反射 | **是**:Jackson 序列化 Message/ContentBlock/Role、MCP JSON-RPC | reflect-config(`由 tracing agent 实测生成`,比手写可靠) |
| 类路径资源 | 无(不读包内资源) | — |
| 动态代理 | 无(零框架纯接口) | — |
| URL 协议 | **是**:HttpClient 走 https | buildArg `--enable-url-protocols=http,https` |
| 本地方法/线程/进程 | **是**:ProcessBuilder(Bash/MCP 子进程) | 原生支持,无需配置 |
| 反射进主类 | 少量:Main/Cli 无反射;Provider 读取 env | env 读取无反射 |

**结论**:主要是 Jackson 反射。可靠做法 = 用 **native-image-agent**(追踪代理)跑一遍
测试/冒烟,把运行时真实触碰的类写进 `META-INF/native-image/**/reflect-config.json`。

## 3. native-maven-plugin 配置要点(0.10.x)

```xml
<profile id="native">
  <build><plugins><plugin>
    <groupId>org.graalvm.buildtools</groupId>
    <artifactId>native-maven-plugin</artifactId>
    <version>0.10.2</version>
    <extensions>true</extensions>
    <executions>
      <execution>
        <id>build-native</id>
        <goals><goal>compile-no-fork</goal></goals>
        <phase>package</phase>
      </execution>
    </executions>
    <configuration>
      <imageName>jcc</imageName>
      <mainClass>dev.jclaudecode.Main</mainClass>
      <buildArgs>
        <buildArg>--no-fallback</buildArg>            <!-- 拒绝用 JVM 兜底,保证纯原生 -->
        <buildArg>--enable-url-protocols=http,https</buildArg>
        <buildArg>-H:+ReportExceptionStackTraces</buildArg>
      </buildArgs>
    </configuration>
  </plugin></plugins></build>
</profile>
```

- 构建:`mvn -Pnative -DskipTests package` → `target/jcc`(win:`jcc.exe`)
- 前提:**安装 GraalVM JDK 21 并让插件识别 GRAALVM_HOME / JAVA_HOME**
- 元数据来源优先级:项目内 `META-INF/native-image/` > external metadata repo

## 4. 生成反射配置(agent 法,真机验证文化)

```
mvn -q test -DargLine="-agentlib:native-image-agent=config-output-dir=target/native-config"
```
跑完把 `target/native-config/` 下的 reflect-config.json 等拷到
`src/main/resources/META-INF/native-image/dev.jclaudecode/`,提交入库。
(agent 只能在 HotSpot JVM 上跑;native-image 构建时读取这些 json 做静态可达性分析)

## 5. 落地映射(→ SRS v0.11 / ADR-007 / 代码)

| 学到 | 落地 | 说明 |
|---|---|---|
| profile + plugin | pom.xml `native` profile | imageName=jcc / mainClass / buildArgs |
| agent 反射配置 | resources META-INF/native-image/**（由测试跑出来） | Jackson 类全覆盖 |
| 守护测试 | 单测:反射配置 JSON 存在且可解析 | 防配置被误删/写坏 |
| 构建验证 | 安装 GraalVM 后 `mvn -Pnative -DskipTests package` + 二进制 `--help`/`-p` 冒烟 | 冷启动 <100ms 目标(NFR-2) |