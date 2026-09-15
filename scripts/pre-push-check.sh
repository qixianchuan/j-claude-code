#!/usr/bin/env bash
# 推送门禁(R509,审查 §6 路线图 D):推送前跑全量测试,红即拒绝推送。
#
# 为什么需要它:
#   R506 曾发生"把测试提交了、实现漏在 working tree"的事故 —— 推送的 HEAD 测试是红的,
#   而本机直推没有任何闸门。远端 CI(.gitee/workflows/build.yml)其实 round 20 就有,
#   但它是否真的在跑无法在本机验证;这道门禁不依赖远端,本机推送即可生效。
#
# 用法:
#   scripts/pre-push-check.sh
#   JCC_MVN_CMD="bash /tmp/jcc-mvn.sh" scripts/pre-push-check.sh   # 本机 mvn 不可用时
#   JCC_SKIP_PREPUSH=1 ...                                          # 逃生口(明确跳过)
set -uo pipefail

cd "$(dirname "$0")/.." || exit 1

if [ "${JCC_SKIP_PREPUSH:-0}" = "1" ]; then
    echo "[pre-push] JCC_SKIP_PREPUSH=1,已跳过门禁"
    exit 0
fi

# 本机 mvn 启动脚本无法解析 plexus-classworlds 时,用 JCC_MVN_CMD 指定替代命令
MVN=${JCC_MVN_CMD:-mvn}

echo "[pre-push] 运行全量测试: $MVN -B test"
if bash -c "$MVN -B test"; then
    echo "[pre-push] 测试通过,允许推送"
    exit 0
fi

echo "" >&2
echo "[pre-push] 测试未通过 —— 已拒绝推送。" >&2
echo "           请修复后再推;确需强推请显式跳过: JCC_SKIP_PREPUSH=1 git push ..." >&2
exit 1
