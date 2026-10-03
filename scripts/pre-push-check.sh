#!/usr/bin/env bash
# 推送门禁(R509 引入,R511 修环境解析,R513 升级为"测已提交的 HEAD"):推送前跑全量测试,红即拒绝推送。
#
# 为什么需要它:
#   R506 出过"把测试提交了、实现漏在 working tree"的事故 —— 推送的 HEAD 测试是红的,
#   而本机直推没有任何闸门。
#
# R513 为什么改测 HEAD 而不是工作区:
#   R506 事故的本质是"工作区绿、提交树缺文件"。R509-511 的门禁在工作区跑 mvn test ——
#   推送前 working tree 当然绿(实现文件在,只是没 git add),事故类别根本没被覆盖。
#   现在在 HEAD 的干净临时 worktree 里跑,测的才是"将要被推送的那棵树";
#   未提交的改动不随 push 走,本就不该参与门禁。worktree 无 target,首轮全量重编略慢属正常。
#   推送后可再跑 scripts/post-push-verify.sh 校验 origin/master(远端真正长什么样,
#   覆盖其它机器/其它线绕过本机门禁的推送路径)。
#
# 托管 CI 为什么不用:Gitee Go 的 Maven 单测插件官方最高支持 JDK 17(help.gitee.com,
# 2026-09 核对),本仓需要 21;`.gitee/workflows/build.yml`(GH 语法,JDK21)引擎是否
# 实际执行无法在本机验证 —— 保留作第三层,不指望它。两层本地门禁是确定性防线。
#
# 用法:
#   scripts/pre-push-check.sh                                # 测 HEAD(默认)
#   JCC_PREPUSH_REF=origin/master scripts/pre-push-check.sh  # 测远端树(推后校验用)
#   JCC_MVN_CMD="mvn -o" scripts/pre-push-check.sh           # 显式指定 Maven 命令
#   MAVEN_HOME=/path/to/maven scripts/pre-push-check.sh      # 或直接给 Maven 家目录
#   JCC_SKIP_PREPUSH=1 ...                                   # 逃生口(明确跳过)
#
# 退出码语义(刻意区分,别再混为一谈):
#   0 = 测试通过,允许推送
#   1 = 测试未通过,拒绝推送
#   2 = 环境问题(没找到 Maven / 检出失败)—— 这不是测试失败,不许谎报
#
# 耗时与 SSH 空闲超时(2026-10-04 实测,notes/427):
#   门禁要跑全量测试(干净 worktree 首轮全量重编,本机约 4~6 分钟),期间 git 与远端的
#   SSH 连接一直空闲。若推送阶段退出码是 **141**(= 128+13,SIGPIPE)且门禁输出里明明
#   写着"✓ 测试通过",那么几乎可以断定是**连接被空闲超时掐断**,而不是代码有问题。
#   对策二选一:
#     ① 给 SSH 加保活(治本,一次配置长期有效):
#          git config core.sshCommand \
#            "ssh -o ServerAliveInterval=30 -o ServerAliveCountMax=6"
#     ② 确需跳过(仅在测试已由别处验证过时):
#          JCC_SKIP_PREPUSH=1 git push ...
set -uo pipefail

TAG="${JCC_CHECK_TAG:-pre-push}"
cd "$(git rev-parse --show-toplevel 2>/dev/null || echo "$(dirname "$0")/..")" || exit 1

if [ "${JCC_SKIP_PREPUSH:-0}" = "1" ]; then
    echo "[$TAG] JCC_SKIP_PREPUSH=1,已跳过门禁"
    exit 0
fi

REF="${JCC_PREPUSH_REF:-HEAD}"

# ---- 0. 在干净 worktree 里检出待测树(R513)----
TMPBASE=$(mktemp -d) || { echo "[$TAG] ✗ 无法创建临时目录" >&2; exit 2; }
WT="$TMPBASE/wt"
cleanup() {
    # 退出码原样保留:本函数挂在 EXIT trap 上,"清理不该改变判定结果"是这里要显式写下的
    # 不变量。之所以要显式:`return $rc` 比"碰巧不出事"更可靠 —— 后人若把裸 rm 加进
    # trap,或把最后一条命令换成别的,判定与清理的耦合就断了。
    #
    # (2026-10-04 核对过一个错误猜想:曾怀疑"rm 失败会把 exit 0 改成非零、导致绿测试
    #  被判失败"。实测 bash 语义 **并非如此** —— EXIT trap 里最后一条命令失败不会覆盖
    #  脚本退出码。那次推送真正的失败原因是门禁耗时 4~6 分钟后 SSH 空闲超时,
    #  与清理无关,见 docs/notes/427。此处保留 return $rc 是显式化,不声称修了那个 bug。)
    #
    # 清理失败仍要告警:Windows 上 Maven/Java 刚退出、句柄尚未完全释放(或杀毒软件正在
    # 扫描)会让 rm 报 "Device or resource busy",临时目录会残留 —— 静默残留更难排查。
    local rc=$?
    git worktree remove --force "$WT" >/dev/null 2>&1 || git worktree prune >/dev/null 2>&1
    if ! rm -rf "$TMPBASE" 2>/dev/null; then
        echo "" >&2
        echo "[$TAG] ⚠ 临时目录未能完全清理: $TMPBASE" >&2
        echo "         Windows 上多为句柄短暂占用(通常几秒后释放),不影响测试判定;" >&2
        echo "         如需回收请稍后手动删除该目录。" >&2
    fi
    return $rc
}
trap cleanup EXIT

if ! git worktree add --detach "$WT" "$REF" >/dev/null 2>&1; then
    echo "[$TAG] ✗ 无法在临时 worktree 检出 $REF(ref 存在吗?worktree 可用吗?)" >&2
    rm -rf "$TMPBASE"
    exit 2
fi
cd "$WT" || exit 2

# ---- 1. 解析"怎么跑 mvn" -----------------------------------------------------
# R511:必须区分"找不到 Maven"与"测试没过"。R509 初版直接拿 `mvn` 当默认命令,
# 而本机 PATH 上根本没有 mvn —— 命令不存在(127)也被当成"测试未通过",
# 于是每次推送都被拒,还把人往"是不是我代码有问题"上带。
resolve_mvn() {
    # ⓪ 仓库自带的 Maven Wrapper 优先(审查批次 15 一般 2)
    #    .mvn/wrapper/maven-wrapper.properties 钉住了 3.9.11,./mvnw 会自行取用。
    #    放在最前面是因为它**不依赖本机装了什么** —— 而下面 ①②③ 全部依赖
    #    "这台机器恰好有 Maven 且环境变量对"。新增 clone 的人什么都不用配。
    if [ -x ./mvnw ]; then
        echo "./mvnw"
        return 0
    fi
    # ① 显式指定优先
    if [ -n "${JCC_MVN_CMD:-}" ]; then
        echo "$JCC_MVN_CMD"
        return 0
    fi
    # ② PATH 上的 mvn,且真的能跑(有些环境 mvn 在 PATH 但启动脚本坏掉)
    if command -v mvn >/dev/null 2>&1 && mvn -v >/dev/null 2>&1; then
        echo "mvn"
        return 0
    fi
    # ③ 回退:绕过启动脚本,直接用 classworlds Launcher 拉起 Maven
    #    (Git Bash 下 mvn 启动脚本常无法解析 plexus-classworlds;
    #     另注意 `cmd //c ...mvn.cmd` 会被路径转换吃掉 /c,静默什么都不跑)
    local mh="${MAVEN_HOME:-${M2_HOME:-}}"
    if [ -z "$mh" ]; then
        # 候选必须**按版本倒序**取最新:glob 的字典序会让 3.8.3 排在 3.9.11 前面,
        # 早年踩过 —— 挑到旧版后 boot 里的 classworlds 版本对不上,直接 ClassNotFoundException。
        local cands=()
        for cand in /f/environment/apache-maven-* /c/environment/apache-maven-* \
                    /opt/maven* /usr/share/maven "$HOME"/apache-maven-*; do
            [ -f "$cand/bin/m2.conf" ] && cands+=("$cand")
        done
        [ ${#cands[@]} -gt 0 ] && mh=$(printf '%s\n' "${cands[@]}" | sort -Vr | head -1)
    fi
    [ -n "$mh" ] && [ -f "$mh/bin/m2.conf" ] || return 1

    # Windows 版 java 不认 Git-Bash 风格路径(/f/...),必须转成 F:/...;
    # 再统一把 cygpath 给的反斜杠换成正斜杠,避免 classpath 里分隔符混用。
    mh=$(to_win_path "$mh" | tr '\\' '/')
    [ -f "$mh/bin/m2.conf" ] || return 1

    local cp
    cp=$(echo "$mh"/boot/plexus-classworlds-*.jar)   # 先让 shell glob:java 不支持部分通配
    [ -f "$cp" ] || return 1

    local java_bin="java"
    if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then
        java_bin="$JAVA_HOME/bin/java"
    fi

    echo "\"$java_bin\" -classpath \"$cp\" \"-Dmaven.home=$mh\"" \
         "\"-Dclassworlds.conf=$mh/bin/m2.conf\"" \
         "\"-Dmaven.multiModuleProjectDirectory=$(to_win_path "$PWD" | tr '\\' '/')\"" \
         org.codehaus.plexus.classworlds.launcher.Launcher
}

# /f/environment/x -> F:/environment/x(Windows 版 java 只认这种)
to_win_path() {
    local p="$1"
    if command -v cygpath >/dev/null 2>&1; then
        cygpath -w "$p" 2>/dev/null && return
    fi
    echo "$p" | sed -E 's#^/([a-zA-Z])/#\1:/#'
}

MVN_CMD=""
if ! MVN_CMD=$(resolve_mvn); then
    echo "" >&2
    echo "[$TAG] ✗ 未找到可用的 Maven —— 这是环境问题,不是测试失败。" >&2
    echo "           本仓已带 Maven Wrapper(./mvnw),若上面没生效请检查:" >&2
    echo "             ① git clone 是否完整(Wrapper 脚本可能被 .gitattributes 过滤掉)" >&2
    echo "             ② ./mvnw 是否有可执行位(chmod +x mvnw)" >&2
    echo "           或手动指定: ③ 把 mvn 加入 PATH  ④ 设 MAVEN_HOME=<maven 家目录>" >&2
    echo "                       ⑤ 设 JCC_MVN_CMD=\"<你的 mvn 命令>\"" >&2
    echo "           确需强推: JCC_SKIP_PREPUSH=1 git push ..." >&2
    exit 2
fi

# ---- 2. 跑全量测试 -----------------------------------------------------------
# R511:既要看到实时输出,又要能判断"Maven 到底跑起来没有"。
# 命令本身起不来(路径/版本不对)同样是非 0 退出,若一律报"测试未通过"就是撒谎。
echo "[$TAG] 检出 $REF 到临时 worktree,运行全量测试: $MVN_CMD -B test"
LOG=$(mktemp)
bash -c "$MVN_CMD -B test" 2>&1 | tee "$LOG"
rc=${PIPESTATUS[0]}

if [ "$rc" -eq 0 ] && grep -q "BUILD SUCCESS" "$LOG"; then
    # 覆盖率摘要(审查批次 15 建议):门禁已保证不低于阈值(BUNDLE 0.75 / PACKAGE 0.50,
    # pom.xml jacoco:check),所以这里不判成败,只回答另一个问题 —— **这次改动把覆盖率
    # 推向哪边了**,并指出当前最该补测的包。只读 jacoco.csv,不额外跑工具。
    if [ -f target/site/jacoco/jacoco.csv ]; then
        COV=$(awk -F, 'NR>1 {m+=$4; c+=$5} END {if (m+c>0) printf "%.1f", 100*c/(m+c); else print "n/a"}' \
              target/site/jacoco/jacoco.csv)
        echo "[$TAG]   指令覆盖率:$COV%(门禁 BUNDLE≥75 / PACKAGE≥50,已通过)"
        # 最弱的三个包 —— 直接指向"下一步该补哪些测试"。
        # 输出"右对齐数字 + 空格 + 包名",sort -n 按数字前缀排;包名取 substr(p,15),
        # 去掉 "dev.jclaudecode." 前缀(根包 dev.jclaudecode 无后缀时为空,可接受)。
        awk -F, 'NR>1 {m[$2]+=$4; c[$2]+=$5}
                END {for (p in m) {t=m[p]+c[p]; if (t>0) printf "%6.1f  %s\n", 100*c[p]/t, substr(p,15)}}' \
            target/site/jacoco/jacoco.csv | sort -n | head -3
    fi
    rm -f "$LOG"
    echo "[$TAG] ✓ 测试通过,允许推送(被测树: $REF)"
    exit 0
fi

if ! grep -qE "Tests run:|BUILD" "$LOG"; then
    rm -f "$LOG"
    echo "" >&2
    echo "[$TAG] ✗ Maven 没能真正执行 —— 这是环境问题,不是测试失败。" >&2
    echo "           上面若出现 ClassNotFoundException / 找不到主类,多半是 Maven 家目录" >&2
    echo "           挑错了版本或路径格式不对;请显式设 JCC_MVN_CMD 或 MAVEN_HOME 规避。" >&2
    echo "           确需强推: JCC_SKIP_PREPUSH=1 git push ..." >&2
    exit 2
fi

rm -f "$LOG"
echo "" >&2
echo "[$TAG] ✗ 测试未通过 —— 已拒绝推送(被测树: $REF)。" >&2
echo "           请修复后再推;确需强推请显式跳过: JCC_SKIP_PREPUSH=1 git push ..." >&2
exit 1
