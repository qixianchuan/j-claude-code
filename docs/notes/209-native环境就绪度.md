# 209 · native 重建环境就绪度报告(R272,round 272)

> 学习轮(2026-09-09)
> 依据:plan R272 行 + notes/145 D2 前置条件核实。逐项实测,非纸面推断。

---

## 1. 就绪度总表

| 组件 | 要求 | 实测结果 | 就绪 |
|---|---|---|---|
| GraalVM | 21.x 含 native-image | `F:/environment/graalvm-jdk-21_windows-x64_bin/graalvm-jdk-21.0.12+7.1`;`native-image.cmd --version` → **native-image 21.0.12**(Substrate VM serial GC, compressed refs) | ✅ |
| JDK | 21 LTS | GraalVM 自带 java 21.0.12 LTS;系统 JDK 21.0.12 独立存在 | ✅ |
| MSVC 链接器 | VS2022 Build Tools + VC Tools | `C:/Program Files (x86)/Microsoft Visual Studio/2022/BuildTools`;**MSVC 14.44.35207** 已装 | ✅ |
| Windows SDK |链接时需要 | 待 native 构建实测确认(未单独探测;Build Tools 安装器通常含) | ⚠️ R273 实测定论 |
| Maven | 3.9.x | 3.9.11(F:/environment) | ✅ |
| pom native profile | -Pnative 可用 | round 30 曾成功构建过一次(profile 存在) | ✅ |

## 2. 与既往认知的修正

- notes/145 时代结论"GraalVM bin 不可直连"**已过时**:当时缺的是调用方式(native-image.cmd 需经 cmd //c 且工作目录在 bin 下),组件本身早已就位。
- VS2022 Build Tools 在既往记录中"未就绪",实测 MSVC 14.44 已装——**主要阻塞项已解除**。

## 3. R273 执行指引

```bash
# 预期命令(GRAAL=/f/environment/graalvm-jdk-21_windows-x64_bin/graalvm-jdk-21.0.12+7.1)
JAVA_HOME="$GRAAL" PATH="$GRAAL/bin:$PATH" mvn -Pnative -DskipTests package
# 若报缺 cl.exe/链接环境:native-image 会自动探测 VS 安装(vcvars64);
# 失败再查 Windows SDK 组件
```

| 项 | 内容 |
|---|---|
| 预期产物 | target/jcc.exe |
| 冒烟 | jcc --version → "jcc 0.4.0";--help;无 API key 启动提示 |
| 基线对照 | JAR 启动 291-322ms(notes/196/197) |
| 降级 | 构建失败则记录卡点,不硬改 pom(plan R273 备注) |

## 4. 结论

**环境基本就绪**(5/6 确认,1 项待实测),R273 可直接进入构建+冒烟,无需用户安装任何组件。
