#!/usr/bin/env bash
# =============================================================
# jClaudeCode 发布脚本(round 20 工程化收尾)
#
# 用途:构建多平台分发包并归档到 dist/ 目录。
#   版本号单一来源 = pom.xml 的 <version>(→ jar Manifest Implementation-Version)
#
# 用法:
#   scripts/release.sh            # 只打 shaded jar(全平台通用,JDK21+ 运行)
#   scripts/release.sh native     # 额外打 Windows native exe(需 GraalVM + VS2022 MSVC)
#
# 产物:
#   dist/jcc-<version>/jcc.jar            # 全平台 jar(Windows/Linux/macOS,JDK21+)
#   dist/jcc-<version>/jcc.exe            # Windows 原生(native 参数时,GraalVM 构建)
#   dist/jcc-<version>/README.md          # 分发说明副本
#   dist/jcc-<version>/sha256sums.txt     # 校验和
# =============================================================
set -euo pipefail
cd "$(dirname "$0")/.."

# --- 定位 mvn ---
# 审查批次 13 一般 1(与 15 一般 2 合并处理):优先用仓库自带的 Maven Wrapper。
# 原来这一整段都建立在"本机恰好装了 Maven、且装在哪我知道"之上 ——
# 连兜底候选都是硬编码的 /f/environment/apache-maven-3.9.11(某台开发机的磁盘布局)。
# 有了 ./mvnw,发布不再依赖任何本机状态,版本由 .mvn/wrapper/maven-wrapper.properties 钉死。
MVN=""
if [ -x ./mvnw ]; then
  MVN="./mvnw"
elif [ -n "${MAVEN_HOME:-}" ] && [ -x "$MAVEN_HOME/bin/mvn" ]; then
  MVN="$MAVEN_HOME/bin/mvn"
elif command -v mvn >/dev/null 2>&1; then
  MVN="$(command -v mvn)"
else
  echo "找不到 mvn。优先用仓库自带的 ./mvnw(请确认 clone 完整且已 chmod +x mvnw);" >&2
  echo "或设置 MAVEN_HOME=<maven 家目录> / 把 mvn 加入 PATH。" >&2
  exit 1
fi
echo "==> mvn 位置:$MVN"

# --- 版本号:只从 pom.xml 读,拒绝二次维护 ---
# 审查批次 13 一般 1:原用 grep -oP,那是 GNU 扩展 —— macOS 自带的 BSD grep 与
# busybox grep 都不支持,而本脚本头部明说产物"全平台通用"。BSD 上 VERSION 会解析成
# 空串,后果是双重的:DIST 变成 "dist/jcc-"(无版本号目录),且下面
# case 的 *"$VERSION"* 恒匹配(空串是任意串的子串),版本校验形同虚设。
# 改用 POSIX sed。空结果必须当场失败,不能带着空版本继续走。
VERSION=$(sed -n 's:.*<version>\(.*\)</version>.*:\1:p' pom.xml | head -1)
[ -n "$VERSION" ] || { echo "解析 pom.xml 版本号失败(脚本要求 sed 支持 \(..\) 捕获)"; exit 1; }
# 再挡一层"抓到的是别的东西":pom.xml 里还有 ${jackson.version} 之类的插件/属性版本。
# 当前 pom 没有 <parent>,head -1 取到的就是项目自身版本;但若将来引入 <parent>,
# 第一个 <version> 会变成父版本,再或者顺序一变就可能抓到 ${...} 占位符 ——
# 那会让 dist/jcc-${jackson.version}/ 这种目录名一路走到底。占位符一律当场拒绝。
case "$VERSION" in
  *'${'*) echo "解析到的版本号是属性占位符,说明抓错了元素: $VERSION" >&2; exit 1 ;;
esac
echo "==> 版本:$VERSION(来源:pom.xml)"

# --- sha256 工具选型(阶段 5)---
# 脚本头部承诺产物"全平台通用",但 sha256sum 是 GNU coreutils 的命令 ——
# macOS/BSD 只有 `shasum -a 256`。原实现直接在 macOS 上报 command not found,
# 且因为 set -e 当场中止,与"全平台"的承诺矛盾。
if command -v sha256sum >/dev/null 2>&1; then
  SHA256="sha256sum"
elif command -v shasum >/dev/null 2>&1; then
  SHA256="shasum -a 256"
else
  echo "[FATAL] 找不到 sha256sum 或 shasum,无法生成校验和" >&2
  exit 1
fi
echo "==> sha256 工具:$SHA256"

# --- 1. 构建 shaded jar(全平台) ---
echo "==> mvn package(shaded jar)..."
"$MVN" -q -DskipTests package
test -f target/jcc.jar || { echo "构建失败:target/jcc.jar 不存在"; exit 1; }

# target 阶段校验和(notes/207 D1,round 270):发布前即可校验,不依赖 dist 归档
# $SHA256 刻意不加引号:BSD 分支的值是 "shasum -a 256"(带空格),需要按词展开。
(cd target && $SHA256 jcc.jar > jcc.jar.sha256)
echo "==> target/jcc.jar.sha256 已生成"

# --- 2. 可选:native exe(Windows,GraalVM + MSVC) ---
DO_NATIVE="${1:-}"
EXE=""
if [ "$DO_NATIVE" = "native" ]; then
  echo "==> mvn -Pnative(native exe,需要 GraalVM + VS2022 MSVC)..."
  "$MVN" -q -Pnative -DskipTests package
  # 阶段 5:明确要求 native 却没产出 exe ≠ "可以跳过"。
  # 原实现只 echo 一行警告就继续,最后照常打印"发布完成" —— 调用方以为拿到了 native 包,
  # 实际只有 jar。这与本脚本下面"版本不一致必须失败"是同一类问题:
  # 明确要求的产物没出来,发布就不能报成功。
  if [ ! -f target/jcc.exe ]; then
    echo "[FATAL] 指定了 native,但未产出 target/jcc.exe;发布中止" >&2
    echo "        前置条件见开发指南 §2.2(GraalVM JDK21 + VS2022 MSVC)," >&2
    echo "        或用 build-native.bat 先单独验证工具链是否就绪。" >&2
    exit 1
  fi
  EXE="jcc.exe"
fi

# --- 3. 归档到 dist/ ---
DIST="dist/jcc-$VERSION"
rm -rf "$DIST"
mkdir -p "$DIST"

cp target/jcc.jar "$DIST/jcc.jar"
[ -n "$EXE" ] && cp "target/$EXE" "$DIST/$EXE"
cp README.md "$DIST/README.md"

# 冒烟:jar 版本与 pom 一致
# 审查批次 13 一般 2:原先不一致只 echo 警告就继续,并在最后照常打印"发布完成"。
# 触发路径现实得很:mvn package 若因故跳过了 shade,残留的旧 target/jcc.jar 仍在,
# test -f 检查会通过 —— 于是归档出去的是版本号对不上的包,而唯一的信号是一行警告。
# 冒烟检查的价值就在于拦住这种包,所以它必须能失败。
command -v java >/dev/null 2>&1 || {
  echo "[FATAL] 找不到 java,无法做版本冒烟;请安装 JDK21+ 并加入 PATH" >&2
  exit 1
}
JAR_V=$(java -jar "$DIST/jcc.jar" --help 2>&1 | head -1)
echo "==> 冒烟:$JAR_V"
case "$JAR_V" in
  *"$VERSION"*) echo "==> OK:jar 版本匹配 $VERSION" ;;
  *) echo "[FATAL] jar 显示版本与 pom 不一致(期望含 $VERSION): $JAR_V" >&2
     echo "         多半是 target/ 里有上一次的残留产物;先 mvn clean 再重试。" >&2
     exit 1 ;;
esac

# 校验和
# 审查批次 13 一般 3:原式把失败用 || true 吞掉,然后照样打印"发布完成" ——
# 磁盘满/权限不足时交付一个空或残缺的 sha256sums.txt,用户拿它校验必然失败,
# 而发布流程全程显示成功。改为失败即中止,并确认文件非空。
(cd "$DIST" && $SHA256 jcc.jar $EXE > sha256sums.txt) || {
  echo "[FATAL] 校验和生成失败,发布中止" >&2; exit 1; }
test -s "$DIST/sha256sums.txt" || { echo "[FATAL] sha256sums.txt 为空,发布中止" >&2; exit 1; }

echo "==> 发布完成:dist/jcc-$VERSION/"
ls -la "$DIST"
