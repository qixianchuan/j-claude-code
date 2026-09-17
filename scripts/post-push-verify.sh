#!/usr/bin/env bash
# 推送后校验(R513):验证 origin/master 那棵树(远端真正的内容)在干净 worktree 里全绿。
#
# 与 pre-push 的分工:pre-push 测"将要推送的 HEAD"(本机视角,推送前拦截);
# 本脚本测"远端实际长什么样" —— 覆盖其它机器/其它线绕过本机门禁的推送路径,
# 也兜住一切 pre-push 漏网情形(逃生口强推等)。建议每次推送后顺手跑一遍。
#
# 用法: scripts/post-push-verify.sh
# 退出码语义与 pre-push 相同:0 通过 / 1 测试未通过 / 2 环境问题。
set -uo pipefail

git fetch origin master >/dev/null 2>&1 || {
    echo "[post-push] ✗ 无法 fetch origin(网络或远端问题)" >&2
    exit 2
}

JCC_CHECK_TAG=post-push JCC_PREPUSH_REF=origin/master \
    exec bash "$(dirname "$0")/pre-push-check.sh"
