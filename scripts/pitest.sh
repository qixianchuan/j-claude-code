#!/usr/bin/env bash
# 变异测试入口(R515 常态化):对 tool/loop/session 三个核心包跑 PiTest。
#
# 用法:
#   scripts/pitest.sh                     # 全量三包(分钟级,首轮需联网下载 pitest 构件)
#   JCC_MVN_CMD="mvn -o" scripts/pitest.sh
#
# 说明:
# - 产出 target/pit-reports/(HTML + XML);基线(2026-09-17):1922 变异 / 杀死 57% /
#   测试强度 66%,记录于 docs/notes/422。提升杀mutant率请对着 HTML 报告的存活点补断言。
# - 刻意不挂进 pre-push 门禁(分钟级 × 每次推送不可接受);常态化 = 一条命令随时可跑。
# - PiTest 的 minion 不继承 surefire 系统属性,pom 里已用 jvmArgs 同源传递 jcc.home。
set -uo pipefail

cd "$(dirname "$0")/.." || exit 1

MVN="${JCC_MVN_CMD:-}"
if [ -z "$MVN" ]; then
    if command -v mvn >/dev/null 2>&1; then
        MVN="mvn"
    elif command -v mvn.cmd >/dev/null 2>&1; then
        MVN="mvn.cmd"
    else
        echo "[pitest] ✗ PATH 上没有 mvn;请设 JCC_MVN_CMD(例:JCC_MVN_CMD=\"F:/environment/apache-maven-3.9.11/bin/mvn.cmd\")" >&2
        exit 2
    fi
fi

echo "[pitest] 变异测试开始(tool/loop/session 三包,分钟级)…"
exec bash -c "\"$MVN\" -B -Ppit test-compile org.pitest:pitest-maven:mutationCoverage"
