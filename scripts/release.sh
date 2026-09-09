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

# --- 定位 mvn(PATH 缺失时探测常见安装点) ---
MVN="${MAVEN_HOME:-}/bin/mvn"
if ! command -v "${MVN:-mvn}" >/dev/null 2>&1; then
  MVN="$(command -v mvn || true)"
fi
if [ -z "$MVN" ] || ! command -v "$MVN" >/dev/null 2>&1; then
  for cand in /f/environment/apache-maven-3.9.11/bin/mvn /opt/maven/bin/mvn /usr/local/maven/bin/mvn; do
    [ -x "$cand" ] && MVN="$cand" && break
  done
fi
command -v "$MVN" >/dev/null 2>&1 || { echo "找不到 mvn:请设置 PATH 或 MAVEN_HOME"; exit 1; }
echo "==> mvn 位置:$MVN"

# --- 版本号:只从 pom.xml 读,拒绝二次维护 ---
VERSION=$(grep -oP '(?<=<version>)[^<]+' pom.xml | head -1)
echo "==> 版本:$VERSION(来源:pom.xml)"

# --- 1. 构建 shaded jar(全平台) ---
echo "==> mvn package(shaded jar)..."
"$MVN" -q -DskipTests package
test -f target/jcc.jar || { echo "构建失败:target/jcc.jar 不存在"; exit 1; }

# target 阶段校验和(notes/207 D1,round 270):发布前即可校验,不依赖 dist 归档
(cd target && sha256sum jcc.jar > jcc.jar.sha256)
echo "==> target/jcc.jar.sha256 已生成"

# --- 2. 可选:native exe(Windows,GraalVM + MSVC) ---
DO_NATIVE="${1:-}"
EXE=""
if [ "$DO_NATIVE" = "native" ]; then
  echo "==> mvn -Pnative(native exe,需要 GraalVM + VS2022 MSVC)..."
  "$MVN" -q -Pnative -DskipTests package
  test -f target/jcc.exe && EXE="jcc.exe" || { echo "警告:native 构建未产出 jcc.exe,跳过"; }
fi

# --- 3. 归档到 dist/ ---
DIST="dist/jcc-$VERSION"
rm -rf "$DIST"
mkdir -p "$DIST"

cp target/jcc.jar "$DIST/jcc.jar"
[ -n "$EXE" ] && cp "target/$EXE" "$DIST/$EXE"
cp README.md "$DIST/README.md"

# 冒烟:jar 版本与 pom 一致
JAR_V=$(java -jar "$DIST/jcc.jar" --help 2>&1 | head -1)
echo "==> 冒烟:$JAR_V"
case "$JAR_V" in
  *"$VERSION"*) echo "OK:jar 版本匹配 $VERSION" ;;
  *) echo "警告:jar 显示版本与 pom 不一致: $JAR_V" ;;
esac

# 校验和
(cd "$DIST" && sha256sum jcc.jar $EXE > sha256sums.txt 2>/dev/null || true)

echo "==> 发布完成:dist/jcc-$VERSION/"
ls -la "$DIST"
