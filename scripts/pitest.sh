#!/usr/bin/env bash
# 变异测试入口(R515 常态化):对 tool/loop/session 三个核心包跑 PiTest。
#
# 用法:
#   scripts/pitest.sh                     # 全量三包(分钟级,首轮需联网下载 pitest 构件)
#   PIT_PACKAGE=session scripts/pitest.sh # 单包分片(默认 targetTests 同包;可加 PIT_TESTS 覆盖)
#   JCC_MVN_CMD="mvn -o" scripts/pitest.sh
#
# 分片记录(2026-12-19, package-local targetTests):
#   session: 194 mutations / 110 killed (57%) / test strength 67% / line coverage 82% / 16s;
#   tool、loop: 仍在部分测试上出现 PIT Minion TIMED_OUT(尤其 tool 的长超时契约测试),
#   尚未形成新的全三包可比基线;全三包基线仍是 2026-09-17 的 1922/57%/66%。
#
# 说明:
# - 产出 target/pit-reports/(HTML + XML);全三包基线(2026-09-17):1922 变异 / 杀死 57% /
#   测试强度 66%,记录于 docs/notes/422。提升杀mutant率请对着 HTML 报告的存活点补断言。
# - 定向复核(2026-12-17 第 29~34 批,不改全三包基线):WebSearchTool 31/38 killed(82%,强度 82%);
#   OpenAICompatProvider 106/122 killed(87%,强度 89%);CancellableHttp 11/11 detected(9 killed+2 timed_out,SURVIVED 0);
#   OAuthTokenManager 17/18 killed(94%,无覆盖 0);McpResourceTool 8/8 killed(100%,无覆盖 0);
#   Providers 34/36 killed(94%,无覆盖 2,强度 100%);WebFetchTool 82/97 killed(85%,无覆盖 1,强度 85%);
#   McpTool 45/48 killed(94%,无覆盖 0);McpPromptTool 6/7 killed(86%,无覆盖 0);
#   Tui 18/23 killed(78%,覆盖变异强度 100%,enabled 5 个因 PIT 不采集子进程记无覆盖,行为由子进程测守护);Keys 60/61 killed(98%,无覆盖 0);
#   GlobTool 16/18 killed(89%,无覆盖 0);ReadTool 58/64 killed(91%,无覆盖 0);Doctor 54/58 killed(93%,无覆盖 2,强度 96%);
#   ChangeDiff 105/122 detected(101 killed+4 timed_out,86%,无覆盖 0,强度 86%);OAuthFlow 50/57 killed(88%,无覆盖 0)。(BashTool 第 38 批未重跑 PIT)
#   定向跑法:
#   mvn -B -Ppit test-compile org.pitest:pitest-maven:mutationCoverage \
#       -DtargetClasses=dev.jclaudecode.tool.WebSearchTool \
#       -DtargetTests=dev.jclaudecode.tool.WebSearchToolTest
# - 刻意不挂进 pre-push 门禁(分钟级 × 每次推送不可接受);常态化 = 一条命令随时可跑。
# - PiTest 的 minion 不继承 surefire 系统属性,pom 里已用 jvmArgs 同源传递 jcc.home。
set -uo pipefail

cd "$(dirname "$0")/.." || exit 1

MVN="${JCC_MVN_CMD:-}"
if [ -z "$MVN" ]; then
    # 阶段 5:与 pre-push-check.sh / release.sh / build-native.bat 保持同一口径 ——
    # 仓库自带的 ./mvnw 优先。此前这里只看 PATH,而本机 PATH 上没有 mvn,
    # 于是 scripts/pitest.sh 在默认环境下直接 exit 2(与其"一条命令随时可跑"的定位矛盾)。
    if [ -x ./mvnw ]; then
        MVN="./mvnw"
    elif command -v mvn >/dev/null 2>&1; then
        MVN="mvn"
    elif command -v mvn.cmd >/dev/null 2>&1; then
        MVN="mvn.cmd"
    else
        echo "[pitest] ✗ 找不到 Maven:仓库的 ./mvnw 不可用,PATH 上也没有 mvn。" >&2
        echo "          请确认 clone 完整(mvnw 需有可执行位),或设 JCC_MVN_CMD。" >&2
        exit 2
    fi
fi

if [ -n "${PIT_PACKAGE:-}" ]; then
    TESTS="${PIT_TESTS:-dev.jclaudecode.${PIT_PACKAGE}.*}"
    echo "[pitest] 变异测试分片:${PIT_PACKAGE}(targetTests=${TESTS})…"
    exec bash -c "\"$MVN\" -B -Ppit test-compile org.pitest:pitest-maven:mutationCoverage -DtargetClasses=dev.jclaudecode.${PIT_PACKAGE}.* -DtargetTests=${TESTS}"
fi
echo "[pitest] 变异测试开始(tool/loop/session 三包,分钟级)…"
exec bash -c "\"$MVN\" -B -Ppit test-compile org.pitest:pitest-maven:mutationCoverage"
