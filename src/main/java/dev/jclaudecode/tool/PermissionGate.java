package dev.jclaudecode.tool;

import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 权限门(ADR-003 / notes/13):确定性的裁决顺序,不散落 if。
 *
 * 裁决顺序(v0.2,官方口径见 notes/04,持久化见 notes/13):
 *   1. deny 规则命中(settings 文件 + 内存)→ DENIED;
 *   2. bypassAll(--dangerously-skip-permissions)→ ALLOWED(由 CLI 层负责显著警告,NFR-3);
 *   3. 工具级只读且路径在 cwd 内 → ALLOWED;
 *   4. Bash 命令落在内置只读命令集(首词匹配)→ ALLOWED;
 *   5. allow 规则命中(settings 文件 + 会话记忆)→ ALLOWED;
 *   6. 其余 → ASK(由交互层弹"允许一次 / 本次会话 / 永久[仅Bash] / 拒绝")。
 *
 * 规则形态:`Tool` | `Tool(exact)` | `Tool(prefix *)` | `Tool(/regex/)`(notes/43);
 * allow 规则对 Bash 复合命令做拆段逐段裁决、命令替换一律不放行(探针回归修复);
 * wrapper 剥离、参数级规则等官方细节暂不实现(记录于 ADR-003 开放问题)。
 *
 * 不变量:
 * - deny 永远压倒一切(包括 bypassAll 与 plan 模式),用户显式禁止的命令不会被任何开关打开;
 * - 裁决是纯函数式判定(只读内存规则集),真正的"弹窗询问"发生在返回 ASK 之后,由交互层做;
 * - "本次会话允许"只进内存不落盘,"永久允许"由 {@link SettingsManager#saveProjectAllow} 写入项目文件。
 *
 * 协作:规则来源 {@link SettingsManager};只读命令判定 {@link #isReadOnlyCommand(String)}
 * 供 Bash 工具执行前与门内两处共用,保证"门说放行"与"实际执行"口径一致。
 */
public final class PermissionGate {

    /**
     * 命令参数中指向 cwd 外(含经符号链接/junction 跳到外面)的路径。
     *
     * <p>词法探测(绝对路径、{@code ~}、{@code ..}、敏感文件名)见 {@link #referencesSensitivePath};
     * 本方法是它的<b>文件系统补集</b> —— 词法看不出 {@code cat link} 里的 {@code link}
     * 实际指向 {@code ~/.ssh/id_rsa},必须真正 stat 一次。
     *
     * <p>判定口径刻意保守:只对<b>确实存在于磁盘上</b>的参数做解析,不存在的名字直接放过。
     * 这样 {@code ls -la}({@code -la} 是选项)、{@code git status}({@code status} 不是路径)
     * 这类合法只读命令不会被误伤,同时 {@code cat link} 这种真实逃逸会被挡下。
     *
     * <p><b>R548(P1):选项内嵌路径必须一并检查</b>。此前 {@code token.charAt(0) == '-'}
     * 把整个 token 跳过,而大量"只读"命令把路径<b>放在选项的值里</b> ——
     * {@code diff --from-file=<路径>}、{@code grep --file=<路径>}、{@code diff -o<路径>}。
     * 这类 token 以 {@code -} 开头,于是词法检查(看不到 {@code ../} 与 {@code /})
     * 与文件系统补集(**同一处**跳过)两道防线<b>同时失效</b>。实测(真实 junction + 区外文件):
     * <pre>
     *   diff /etc/hosts pkg                 -> false (拦住了)
     *   diff --from-file=/etc/hosts pkg     -> true  (免确认放行)
     *   grep --file=../outside/notes.txt x  -> true  (免确认放行)
     * </pre>
     * 后果是模型可绕过 {@code Read} 工具的 {@link PathSafety} 与越界询问,
     * 把工作区外内容免确认读进上下文 —— 正是本类注释声称要堵的"输出侧后门"。
     *
     * <p>处置:对以 {@code -} 开头的 token,剥出 {@code =} 右侧(或短选项粘连值)再判一次;
     * 剥出来的部分仍以 {@code -} 开头(纯选项)才放过。
     */
    private static boolean referencesPathOutsideCwd(String command, Path cwd) {
        if (cwd == null) {
            return false;
        }
        for (String token : command.split("\\s+")) {
            if (token.isEmpty()) {
                continue;
            }
            for (String candidateText : pathCandidatesOf(token)) {
                if (candidateText.isEmpty()) {
                    continue;
                }
                Path candidate;
                try {
                    Path raw = Path.of(candidateText);
                    candidate = raw.isAbsolute() ? raw : cwd.resolve(raw);
                } catch (InvalidPathException e) {
                    return true; // 非法路径名 → 交给调用方询问
                }
                // NOFOLLOW:悬空链接也要看 —— 它现在读不出东西,但不代表安全
                if (!Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                if (!PathSafety.isInside(cwd, candidate)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 从一个命令行 token 里剥出所有<b>可能是路径</b>的片段(R548)。
     *
     * <p>覆盖三种形态,与 {@link #referencesSensitivePath} 共用同一份剥离逻辑:
     * <ol>
     *   <li>普通 token({@code notes.txt}、{@code ../x}) → 自身;</li>
     *   <li>长选项带值({@code --from-file=<值>}、{@code --file=<值>}) → {@code =} 右侧;</li>
     *   <li>短选项粘连值({@code -o<值>}、{@code -f<值>}) → 短选项名之后的剩余部分。</li>
     * </ol>
     *
     * <p><b>为什么短选项只认"粘连"形态</b>:{@code -la} 这类合法开关({@code ls -la})
     * 与 {@code -f/etc/hosts}({@code grep -f/<路径>}) 在字面上无法区分,故只把
     * "短选项后紧跟路径分隔符/盘符/家目录/上跳"的形态当作候选 —— 纯字母开关不受影响。
     * 这一步只增加"多判一次",不会误伤合法只读命令:剥出来的片段若不存在于磁盘,
     * 上层直接放过(与既有保守口径一致)。
     *
     * @param token 命令行按空白切分出的单个 token
     * @return 可能是路径的片段(至少一个;纯选项返回空串元素,由调用方跳过)
     */
    private static List<String> pathCandidatesOf(String token) {
        List<String> out = new ArrayList<>(2);
        if (!token.startsWith("-")) {
            out.add(token);
            return out;
        }
        int eq = token.indexOf('=');
        if (eq >= 0) {
            // --name=value / -n=value:右侧是值
            out.add(token.substring(eq + 1));
            return out;
        }
        // 短选项粘连值:-o<path>、-f<path>。仅当选项名后紧跟"看起来像路径"的字符才认,
        // 避免把 -la / -n5 这类合法开关当成路径。
        int i = 1;
        while (i < token.length() && token.charAt(i) == '-') {
            i++; // 跳过 "--" 前缀
        }
        int nameStart = i;
        while (i < token.length() && isShortOptionChar(token.charAt(i))) {
            i++;
        }
        if (i > nameStart && i < token.length() && looksLikePathValue(token.charAt(i))) {
            out.add(token.substring(i));
            return out;
        }
        out.add(""); // 纯选项:无路径片段
        return out;
    }

    /** 短选项名字符(单字母或常见缩写);遇到非字母即视为"粘连值"开始。 */
    private static boolean isShortOptionChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    /** 粘连值首字符是否"看起来像路径"(路径分隔符/盘符/家目录/上跳/点)。 */
    private static boolean looksLikePathValue(char c) {
        return c == '/' || c == '\\' || c == '~' || c == '.' || c == ':';
    }

    /**
     * 工具内置只读命令清单(notes/04 §4-1)。
     *
     * <p>仅收录"无论给什么参数都不会写盘"的命令。{@code git} / {@code echo} / {@code find}
     * / {@code cd} / {@code du} 已移除:{@code git push}、{@code git reset --hard}、
     * {@code echo x > f}、{@code find . -delete} 都是写操作,首词匹配会把它们误判为只读
     * (审查 round 28 修复)。
     *
     * <p><b>平台前提(挂账 7.1,记录在案、不改行为)</b>:这份清单按 <b>POSIX</b> 命令语义
     * 收录,而 Windows 的默认 shell 是 PowerShell({@link ShellRunner#commandLine})——
     * 那里 {@code cat} 是 {@code Get-Content} 别名、{@code grep}/{@code diff} 分别是
     * {@code Select-String}/{@code Compare-Object} 别名,参数与输出语义都不同。
     * 即"只读白名单"在 Windows 上校验的是 PowerShell 别名,而非注释引用的 POSIX 语义。
     * 按平台分流白名单会改变既有裁决与测试口径,属产品决策;本轮只把前提写明,
     * 不轻易动白名单本身。
     */
    private static final Set<String> READ_ONLY_COMMANDS =
            Set.of("ls", "cat", "pwd", "head", "tail", "grep", "wc",
                    "which", "diff", "stat");

    /**
     * git 只读子命令白名单。
     *
     * <p>{@code git} 本身既能读也能写({@code push} / {@code reset --hard} / {@code clean -fd}),
     * 不能整体当只读;按子命令判定的前提是已排除重定向与连接符,故
     * {@code git log > f}、{@code git status && git push} 会先被危险标记拦下。
     *
     * <p>{@code config}/{@code tag}/{@code branch}/{@code remote} 已移除(审查 round 340):
     * 带参数时全是写盘操作 —— {@code git config --global core.hooksPath <dir>} 会持久化
     * hook(下次 commit 执行任意代码),{@code git tag v1}/{@code git branch feat}/
     * {@code git remote add} 直接改仓库;不带参数的只读用法宁可多问一次。
     *
     * <p>{@code ls-remote} 已移除(R519 / notes/428,审查批次 1 P3):它本地只读,但会向
     * 参数里的任意 URL 发网络请求(含内网地址)。WebFetch/WebSearch 都标了非只读、
     * 逐次确认,网络出口口径必须一致 —— 否则 {@code git ls-remote http://internal:8080}
     * 就是提示注入手里免确认的探测面。
     */
    private static final Set<String> GIT_READ_ONLY_SUBCOMMANDS =
            Set.of("status", "log", "diff", "show", "ls-files", "rev-parse",
                    "describe", "blame");

    /**
     * 出现任一子串即视为"复合/改写意图",不再享受只读免确认。
     *
     * <p>{@code <} 必须收录(审查 round 488):它是<b>输入</b>重定向,同样能把命令的读写面
     * 改到 cwd 之外,而此前只拦了输出方向的 {@code >}。实测漏拦时
     * {@code cat < /etc/passwd}、{@code head < ~/.ssh/id_rsa} 会被判为只读免确认放行
     * ——{@code Read} 工具要过 {@link PathSafety},Bash 这条却不过,等于开了个读侧后门。
     *
     * <p>收录 {@code <} 同时覆盖了进程替换 {@code <(cmd)} 与 {@code >(cmd)}:
     * bash/zsh 下它们会真正执行括号里的命令,而 {@code diff <(id)} 的首词 {@code diff}
     * 恰在只读白名单里 —— 只补 {@code <} 一处即可同时堵住这两条路径。
     */
    private static final List<String> DANGEROUS_TOKENS = buildDangerousTokens();

    /**
     * 组装"复合/改写意图"标记表:固定项 + {@link #CONNECTOR_CHARS} 派生项(R539)。
     *
     * <p>连接符部分必须从唯一真相源派生 —— 此前这里手抄了一份 {@code | & ; \n \r},
     * 与正则那份各改各的。固定项是连接符以外的"改写意图"标记(重定向、命令替换、
     * find 的删除/执行动作),它们不是连接符,不该进 {@link #CONNECTOR_CHARS}。
     */
    private static List<String> buildDangerousTokens() {
        List<String> out = new ArrayList<>(List.of(">", "<", "$(", "`", "-delete", "-exec", "-ok"));
        for (int i = 0; i < CONNECTOR_CHARS.length(); i++) {
            out.add(String.valueOf(CONNECTOR_CHARS.charAt(i)));
        }
        return List.copyOf(out);
    }

    /**
     * git 会写盘的参数(审查 round 488):{@code git diff --output=<file>} 自 git 2.39 起
     * 可把 diff 直接写进文件,而子命令 {@code diff} 在只读白名单内、整串又不含任何
     * {@link #DANGEROUS_TOKENS} —— 会被误判为只读免确认并静默写盘。
     *
     * <p>{@code --output} 用前缀匹配(兼容 {@code --output=path} 与 {@code --output path}),
     * {@code -o} 用等值匹配(避免误伤 {@code --oneline} 这类合法短选项变体)。
     */
    private static final List<String> GIT_WRITE_ARG_PREFIXES = List.of("--output");

    /** git 会写盘的短选项(需等值匹配,见 {@link #GIT_WRITE_ARG_PREFIXES})。 */
    private static final Set<String> GIT_WRITE_ARG_EXACT = Set.of("-o");

    /**
     * 敏感/工作区外路径段(审查 P1-3):只读命令参数里命中任一即降级需确认。
     *
     * <p>免确认只读豁免的本意是"读项目内文件省去确认",不是让 Bash 绕过 Read 工具的
     * PathSafety 把任意文件喂给模型 —— {@code cat ~/.ssh/id_rsa}、{@code cat /etc/passwd}
     * 起首词都在白名单里,却能把工作区外/凭证文件直接喂给模型。与收录 {@code <}
     * (round 488:cat &lt; /etc/passwd 不让输入方向开天窗)同一动机,堵输出侧后门。
     */
    private static final List<String> SENSITIVE_READ_SEGMENTS =
            List.of(".ssh", ".env", ".aws", ".netrc", ".git-credentials", ".gitconfig",
                    "id_rsa", "passwd", "shadow", "authorized_keys", "known_hosts",
                    ".bash_history", ".zsh_history");

    /**
     * 让词法判定失真的 shell 字符(R519 / notes/428):命令里出现即放弃只读豁免。
     *
     * <p>此前修的三类洞(round 488 的输入重定向 {@code <}、审查批次 4 的符号链接、
     * P1-3 的敏感路径段)都建立在"按空白分词后,token 的字面就是 shell 语义"这个
     * 前提上。引号与变量展开打破该前提:字面 {@code $HOME/secret.txt} 不以
     * {@code ~} / {@code /} / 盘符开头,词法探不到;文件系统补集也只看得到 cwd 下的
     * 同名(不存在)文件;而真正执行的 shell 会展开 {@code $HOME}、剥掉引号 ——
     * 实测(jshell 直调 isReadOnlyCommand){@code cat $HOME/secret.txt} 在
     * Windows(PowerShell 的 {@code $HOME})与 POSIX 双双免确认放行,
     * {@code cat '/etc/hosts'}(POSIX 引号)、{@code cat \/etc\/hosts}(POSIX 转义)
     * 同样穿透。这违反的正是 round 488/P1-3 声明的同一条不变量:
     * <b>只读豁免不得把 cwd 之外的内容喂给模型</b>。
     *
     * <p>处置:含 {@code $} / 单引号 / 双引号的命令一律不享受只读豁免(落 ASK)。
     * 反斜杠仅在 POSIX 是转义符(词法盲区),在 Windows 是路径分隔符
     * ({@code cat .\notes.txt} 合法且无盲区),按平台区分以免误伤。
     * 敏感段黑名单天然补不完,不往 {@link #SENSITIVE_READ_SEGMENTS} 加条目当修法。
     */
    private static boolean containsShellOpaqueChars(String command) {
        if (command.indexOf('$') >= 0 || command.indexOf('\'') >= 0 || command.indexOf('"') >= 0) {
            return true;
        }
        // 反斜杠:POSIX 转义盲区(cat \/etc\/hosts 词法探不到);Windows 路径分隔符,放行
        return !ShellRunner.isWindows() && command.indexOf('\\') >= 0;
    }

    /**
     * 命令替换标记(notes/43 探针回归):出现即视为"间接执行任意命令"。
     *
     * <p>{@code echo $(rm -rf /)} 首词是 {@code echo},但真正执行的是替换体里的任意命令;
     * allow 规则匹配的只是整串字面量,看到 {@code $(} 就必须放弃放行。
     */
    private static final List<String> COMMAND_SUBSTITUTION_TOKENS = List.of("$(", "`");

    /** 重定向标记:拆段后的单段含重定向也不放行 —— 输出/输入被改道写盘,规则匹配看不到改道目标。 */
    private static final List<String> REDIRECT_TOKENS = List.of(">", "<");

    /**
     * 复合命令连接符字符集 —— <b>唯一真相源</b>(R539 复审收口)。
     *
     * <p>三个消费者必须同源,否则"什么是复合命令"会出现三份互相不一致的定义:
     * <ol>
     *   <li>{@link #COMMAND_CONNECTOR}:探测"是不是复合命令"(正则,从本串派生);</li>
     *   <li>{@link #isConnectorChar}:按字符切段(从本串派生);</li>
     *   <li>{@link #DANGEROUS_TOKENS}:只读豁免前的拦截清单(连接符部分从本串派生)。</li>
     * </ol>
     *
     * <p><b>为什么必须收成一个常量</b>:R533 只给正则补了单个 {@code &}(修
     * "allow 规则被 {@code &} 放大成免确认执行任意命令"的 P1),另两处当时靠一句
     * "一一对应"的注释维系 —— 注释不是机制。R539 复审复核时确认三份列表确实并存,
     * 于是收敛到这里:改一处即三处生效,漏改在编译期就不可达。
     *
     * <p>语义说明:{@code \r} 是 Windows/PowerShell 的语句分隔符,{@code \n} 是 POSIX 的,
     * {@code ;} / {@code &}(含 {@code &&})/ {@code |}(含 {@code ||})双平台通用;
     * 单个 {@code &} 既是 POSIX 的后台符也是 cmd 的连接符,必须与 {@code &&} 同等对待。
     * 连续出现({@code &&}、{@code ||}、{@code & &})在切段时合并为一个切点,不制造空段。
     */
    private static final String CONNECTOR_CHARS = "&|;\n\r";

    /**
     * 复合命令连接符的探测正则,由 {@link #CONNECTOR_CHARS} 派生(字符类 + 连续合并)。
     *
     * <p>"是否复合命令"的探测({@code find})与"按段裁决"的拆分({@code commandSegments})
     * 共用同一份字符集;{@code +} 让 {@code &&} / {@code ||} 这类两字符连接符只算一个切点。
     *
     * <p><b>单个 {@code &} 的来历(R533 复审)</b>:此前只列了 {@code &&},而
     * {@code git status & rm -rf build} 拆不开,整串被前缀规则 {@code Bash(git status*)}
     * 命中后返回 ALLOWED —— allow 规则被放大成"任意命令免确认执行";deny 侧尾段探测
     * 同样漏判。
     *
     * <p><b>引号内的连接符是数据(R534 复审)</b>:{@code git commit -m "fix: a & b"} 里的
     * {@code &} 不会被 shell 当连接符。本正则不识别引号,故"是否复合"与"按段拆分"
     * 一律经 {@link #hasCommandConnector} / {@link #commandSegments} 先用
     * {@link #maskQuotedSegments} 遮蔽引号内容,再回到本正则判定 —— 正则仍是
     * "什么是连接符"的唯一来源,引号处理不另立一份列表。
     */
    private static final java.util.regex.Pattern COMMAND_CONNECTOR =
            java.util.regex.Pattern.compile("[" + CONNECTOR_CHARS + "]+");

    /** 裁决结果:放行 / 拒绝 / 需询问(三态而非布尔,便于交互层区分"不许做"与"要确认")。 */
    public enum Verdict {
        ALLOWED,
        DENIED,
        ASK
    }

    // (R538 清理)此处原有 Request / JsonArgument 两个 record —— 历史设计的
    // "询问候选"载体,main/test 均无使用点,属死代码,已删。交互层实际经
    // Approver.choose(ToolSpec, JsonNode) 传递参数,不走这两个类型。

    // R504:三个规则容器用写时复制(CopyOnWriteArrayList/Set)——规则读多写少
    // (每次 check 都要遍历,增删只在"永久允许"落账/设置加载时发生),快照语义让
    // 读方(TUI worker 线程的 check)无需任何同步,写方(交互线程)的变更对读方
    // 立即可见。此前是普通 ArrayList/HashSet:变更对其它线程**不保证可见**
    // (且迭代期间并发写会 CME),属于复审 R493 留下的可见性小竞态。
    private final List<String> denyRules = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final List<String> allowRules = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** "本次会话允许"记忆(FR-20/notes/13 D4):Tool(exact) 形态,仅内存,不落盘。 */
    private final Set<String> sessionAllows =
            java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());
    /** volatile:虽然当前只在启动装配时写,防线取全,避免未来误加运行期入口。 */
    private volatile boolean bypassAll;

    /**
     * 权限模式(notes/338,学自 soloncode-ref 的 plan/acceptEdits/sandbox 档位)。
     *
     * <ul>
     *   <li>{@link #DEFAULT} —— 现有行为:只读自动放行,写/执行按规则或询问</li>
     *   <li>{@link #ACCEPT_EDITS} —— 编辑(Edit/Write)免确认;Bash 仍逐条询问</li>
     *   <li>{@link #SANDBOX} —— 最严:只读工具 + 工作区内写 + Bash 只读命令,其余一律拒绝;
     *       <b>优先级高于 bypassAll</b></li>
     * </ul>
     */
    public enum Mode {
        DEFAULT, ACCEPT_EDITS, SANDBOX
    }

    /** 免确认编辑模式下受豁免的工具(刻意只含文件编辑,不含 Bash)。 */
    private static final java.util.Set<String> EDIT_TOOLS = java.util.Set.of("Edit", "Write");

    /** 当前模式;volatile 因为 TUI worker 线程读、输入线程写。 */
    private volatile Mode mode = Mode.DEFAULT;
    /**
     * plan 模式(ADR-003 round 25 / notes/25 D1):非只读工具一律拒绝,只读照常。
     * volatile:与 {@link #mode} 同理 —— TUI 的 plan 切换在按键线程写,
     * 工具裁决在 worker 线程读(R504:此前非 volatile,可见性无保证)。
     */
    private volatile boolean planMode;

    /** 构造一个空规则集(默认:无 deny、无 allow,一切非只读操作都要询问)。 */
    public PermissionGate() {
    }

    /**
     * 从设置文件合并结果构造(settings 层,notes/13 D1)。
     *
     * <p>入参为 null 时视为空列表:settings.json 里只有 allow 没有 deny 是常态,
     * 不应强迫调用方补一个空集合。
     *
     * @param allowRules 允许规则(可为 null)
     * @param denyRules  拒绝规则(可为 null)
     */
    public PermissionGate(List<String> allowRules, List<String> denyRules) {
        if (allowRules != null) {
            this.allowRules.addAll(allowRules);
        }
        if (denyRules != null) {
            this.denyRules.addAll(denyRules);
        }
    }

    /**
     * @return 使用内置默认规则(空规则集)的门实例
     */
    public static PermissionGate defaults() {
        return new PermissionGate();
    }

    /**
     * 追加一条 deny 规则;命中即拒绝,优先级高于 allow / bypassAll / plan 模式。
     *
     * @param rule 规则串,形态见类注释(`Tool` / `Tool(exact)` / `Tool(prefix *)`)
     */
    public void addDenyRule(String rule) {
        denyRules.add(rule);
    }

    /**
     * 追加一条 allow 规则;在 deny、只读豁免之后才参与判定。
     *
     * @param rule 规则串,形态见类注释
     */
    public void addAllowRule(String rule) {
        allowRules.add(rule);
    }

    /**
     * "本次会话允许":以 Tool(exact) 规则入内存(无副作用,进程结束即失效)。
     *
     * <p>不落盘是刻意的:用户在一次调试里点了"本次会话允许",不该让下个会话也免确认。
     *
     * @param rule 精确形态的规则串
     */
    public void allowForSession(String rule) {
        sessionAllows.add(rule);
    }

    /**
     * 开关"跳过全部权限检查"(对应 {@code --dangerously-skip-permissions})。
     *
     * <p>注意:deny 规则仍优先于本开关 —— 显式禁止的命令即便在 bypass 下也不放行。
     *
     * @param bypass true 表示绕过询问
     */
    public void setBypassAll(boolean bypass) {
        this.bypassAll = bypass;
    }

    /** 当前权限模式。 */
    public Mode mode() {
        return mode;
    }

    /** 设置权限模式;null 视为 {@link Mode#DEFAULT}。 */
    public void setMode(Mode m) {
        this.mode = m == null ? Mode.DEFAULT : m;
    }

    /** 模式的可读名(供 /status 与 /mode 提示)。 */
    public String modeName() {
        return switch (mode) {
            case ACCEPT_EDITS -> "acceptEdits";
            case SANDBOX -> "sandbox";
            default -> planMode ? "plan" : "default";
        };
    }

    /** @return 当前是否开启绕过全部权限(--dangerously-skip-permissions) */
    public boolean isBypassAll() {
        return bypassAll;
    }

    /**
     * @return 当前是否处于 plan 模式
     */
    public boolean isPlanMode() {
        return planMode;
    }

    /** 进入/退出 plan 模式(ADR-003 round 25:plan 与 bypass 互斥,D6)。 */
    public void setPlanMode(boolean plan) {
        this.planMode = plan;
    }

    /**
     * 裁决一次工具调用。
     *
     * @param toolName     工具名(Bash/Read/...)
     * @param primaryValue 规则匹配用主值:Bash 为命令串,文件工具为 file_path;其余可为 null
     * @param toolReadOnly 工具是否只读(spec().readOnly())
     * @param insideCwd    文件操作是否在 cwd 内(目录外读取不自动放行;由调用方/工具判定真值)
     * @return {@link Verdict#ALLOWED} 放行 / {@link Verdict#DENIED} 拒绝 / {@link Verdict#ASK} 需询问
     */
    public Verdict check(String toolName, String primaryValue, boolean toolReadOnly, boolean insideCwd) {
        return check(toolName, primaryValue, toolReadOnly, insideCwd, null);
    }

    /**
     * 带 cwd 的裁决入口(审查批次 4 严重 1 修复)。
     *
     * <p>{@code cwd} 只影响 {@code Bash} 的只读命令豁免:传入后 {@link #isReadOnlyCommand(String, Path)}
     * 会真正解析参数里的符号链接,阻止 {@code cat link -> ~/.ssh/id_rsa} 借只读豁免越界。
     * 文件类工具的边界由各自的 {@link PathSafety} 检查负责,不依赖本参数。
     * {@code cwd} 为 {@code null} 时行为与四参重载完全一致。
     *
     * @param cwd 工作目录;{@code null} 表示跳过文件系统解析
     */
    public Verdict check(String toolName, String primaryValue, boolean toolReadOnly, boolean insideCwd,
                         Path cwd) {
        Verdict verdict = checkInner(toolName, primaryValue, toolReadOnly, insideCwd, cwd);
        writeAudit(toolName, primaryValue, verdict);
        return verdict;
    }

    /** R474 测试接缝:非 null 时审计写该文件(默认 null=全局根)。 */
    volatile java.nio.file.Path auditOverride;

    /** 仅测试用:注入审计文件路径。 */
    void setAuditFileForTest(java.nio.file.Path path) {
        this.auditOverride = path;
    }

    /**
     * R474(G86):权限裁决审计——每次 check 落一行 JSONL 到 {@code <JCC_HOME>/audit.jsonl}
     * (time/tool/target/verdict),合规可追溯。{@code JCC_AUDIT=0} 关闭;写失败静默
     * (审计是可观测性设施,不能反过来影响裁决主流程)。target 截断到 200 字符防日志膨胀。
     *
     * <p>R502:加<b>软上限轮转</b> —— 此前只追加、无上限,长期使用 audit.jsonl 无限膨胀
     * (默认开启且无轮转)。超过 {@link #DEFAULT_MAX_AUDIT_BYTES} 时改名保留一代
     * ({@code audit.jsonl.1},REPLACE_EXISTING,磁盘占用上限 ≈ 2×阈值);
     * 轮转失败(Windows 上文件被并发打开等)不丢审计:放弃本轮轮转继续追加,下次再试。
     * 可用系统属性 {@code jcc.audit.maxBytes} 覆盖阈值(测试/脚本用)。
     * 检查+改名+追加整体串行化(实例锁):防并发轮转互踩;审计频率 = 每工具调用一次,无争用。
     */
    private void writeAudit(String toolName, String primaryValue, Verdict verdict) {
        if ("0".equals(System.getenv("JCC_AUDIT"))) {
            return;
        }
        synchronized (auditLock) {
            try {
                java.nio.file.Path auditFile = auditOverride != null ? auditOverride
                        : dev.jclaudecode.JccPaths.globalAssetDir().resolve("audit.jsonl");
                java.nio.file.Files.createDirectories(auditFile.getParent());
                rotateAuditIfNeeded(auditFile);
                String target = primaryValue == null ? "" : primaryValue;
                if (target.length() > 200) {
                    target = dev.jclaudecode.tool.TruncateService.safeCut(target, 200) + "…";
                }
                com.fasterxml.jackson.databind.node.ObjectNode entry =
                        AUDIT_MAPPER.createObjectNode()
                                .put("time", java.time.Instant.now().toString())
                                .put("tool", toolName)
                                .put("target", target)
                                .put("verdict", verdict.name());
                java.nio.file.Files.writeString(auditFile, entry.toString() + System.lineSeparator(),
                        java.nio.charset.StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.CREATE,
                        java.nio.file.StandardOpenOption.APPEND);
            } catch (Exception ignored) {
                // 审计失败静默
            }
        }
    }

    /** R502:审计文件软上限(5MB)。 */
    static final long DEFAULT_MAX_AUDIT_BYTES = 5L * 1024 * 1024;

    /**
     * R538:审计专用的静态 ObjectMapper。此前每次 writeAudit 都 new 一个 —— ObjectNode
     * 的构造并不依赖 mapper 状态,复用零风险;审计频率 = 每工具调用一次,省下的是
     * 纯分配开销。与全仓"MAPPER 静态常量"的既有口径一致(各 Provider/Session 同款)。
     */
    private static final com.fasterxml.jackson.databind.ObjectMapper AUDIT_MAPPER =
            new com.fasterxml.jackson.databind.ObjectMapper();

    /** R502:轮转+追加的互斥锁(实例级:gate 单实例持有全部审计写入)。 */
    private final Object auditLock = new Object();

    /** 轮转阈值:系统属性 {@code jcc.audit.maxBytes} 优先(非法值静默回退默认)。 */
    private static long maxAuditBytes() {
        String p = System.getProperty("jcc.audit.maxBytes");
        if (p != null && !p.isBlank()) {
            try {
                long v = Long.parseLong(p.strip());
                if (v > 0) {
                    return v;
                }
            } catch (NumberFormatException ignored) {
                // 属性写坏用默认值
            }
        }
        return DEFAULT_MAX_AUDIT_BYTES;
    }

    /** R502:超软上限时轮转;R506:可按开关改为 gzip 压缩归档。失败不丢审计,下次再试。 */
    private void rotateAuditIfNeeded(java.nio.file.Path auditFile) {
        try {
            if (!java.nio.file.Files.isRegularFile(auditFile)
                    || java.nio.file.Files.size(auditFile) <= maxAuditBytes()) {
                return;
            }
            String name = auditFile.getFileName().toString();
            if (gzipArchiveEnabled()) {
                // R506:gzip 归档 —— 历史批次只读、JSONL 文本压缩比高;先写 .1.gz 成功后才删
                // 原件(任何一步失败都会走下方 catch:放弃本轮继续追加,下次再试)。
                // 若此前以普通模式轮转过,遗留的 .1 平铺档不再被引用,由用户自行清理。
                java.nio.file.Path gz = auditFile.resolveSibling(name + ".1.gz");
                try (var gzOut = new java.util.zip.GZIPOutputStream(java.nio.file.Files.newOutputStream(gz,
                        java.nio.file.StandardOpenOption.CREATE,
                        java.nio.file.StandardOpenOption.TRUNCATE_EXISTING));
                     java.io.InputStream in = java.nio.file.Files.newInputStream(auditFile)) {
                    in.transferTo(gzOut);
                }
                java.nio.file.Files.delete(auditFile);
            } else {
                java.nio.file.Files.move(auditFile,
                        auditFile.resolveSibling(name + ".1"),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception ignored) {
            // 轮转失败不丢审计:放弃本轮,继续追加,下次 check 再试
        }
    }

    /** R506:gzip 归档开关 —— 属性 {@code jcc.audit.gzip} 优先于环境变量 {@code JCC_AUDIT_GZIP}。 */
    private static boolean gzipArchiveEnabled() {
        String prop = System.getProperty("jcc.audit.gzip");
        if (prop != null && !prop.isBlank()) {
            return prop.strip().equals("1");
        }
        return "1".equals(System.getenv("JCC_AUDIT_GZIP"));
    }

    private Verdict checkInner(String toolName, String primaryValue, boolean toolReadOnly, boolean insideCwd,
                               Path cwd) {
        // R541(P0-1)：路径类规则按"同一资源的多写法"匹配（deny/allow 两侧同口径）
        List<String> ruleTargets = ruleTargets(toolName, primaryValue, cwd);
        if (matchesAny(denyRules, toolName, ruleTargets)) {
            return Verdict.DENIED;
        }
        // round 340 补漏:deny 规则(前缀形态)只对整串命令匹配一次,复合命令中段的
        // deny 命中探测不到 —— 拆段逐段复查,任一段命中即 DENIED("deny 压倒一切")
        if ("Bash".equals(toolName) && primaryValue != null
                && hasCommandConnector(primaryValue)
                && anySegmentDenied(primaryValue, toolName)) {
            return Verdict.DENIED;
        }
        // 沙盒模式(notes/338,学自 soloncode-ref GeneralGroupDo.sandboxMode):
        // 刻意排在 bypassAll **之前** —— 沙盒是"更严"的档位,不能被
        // --dangerously-skip-permissions 顺手打开,否则它就没有存在意义
        if (mode == Mode.SANDBOX) {
            boolean readOnlyTool = toolReadOnly && insideCwd;
            boolean writeInsideCwd = EDIT_TOOLS.contains(toolName) && insideCwd;
            boolean readOnlyCommand = "Bash".equals(toolName) && primaryValue != null
                    && isReadOnlyCommand(primaryValue, cwd);
            return (readOnlyTool || writeInsideCwd || readOnlyCommand)
                    ? Verdict.ALLOWED : Verdict.DENIED;
        }
        // plan 模式(ADR-003 round 25 step 2.5)只允许探索(只读工具 + Bash 只读命令),
        // 写工具/写命令一律拒绝("规划不落盘");只读豁免在 plan 块内自含。
        // R538:刻意排在 bypassAll **之前** —— 与 SANDBOX 同理,"更严"的档位不能被
        // --dangerously-skip-permissions 顺手压掉。此前互斥只靠交互层 planToggle
        // 拒绝"bypass 下开 plan",但状态可能经并发设置变成两者同开,旧顺序下
        // bypass 静默压过 plan,plan 的"只读探索"承诺无声失效。
        if (planMode) {
            boolean readOnlyTool = toolReadOnly && insideCwd;
            boolean readOnlyCommand = toolName.equals("Bash") && primaryValue != null
                    && isReadOnlyCommand(primaryValue, cwd);
            if (!readOnlyTool && !readOnlyCommand) {
                return Verdict.DENIED;
            }
        }
        if (bypassAll) {
            return Verdict.ALLOWED;
        }
        // 接受编辑模式(notes/338,学自 soloncode-ref 的 acceptEdits):文件编辑不再逐个确认,
        // 但两道边界必须留住 —— ① 只免确认编辑类工具(Bash 无论何时都要问,避免"免编辑"
        // 被顺手当成"免命令");② 仍限工作区内:区外写不因本模式放宽 —— Edit/Write 各自的
        // PathSafety.resolveInside 依旧直接拒绝(以 ToolException 报错,而非询问,
        // 见 PathSafety 类注释的"严格/询问"两种策略分工),爆炸半径不变。
        // (R519/notes/428 更正:旧注释写"区外写继续询问",与实际不符 —— 询问只发生在
        // 工具执行前的 ASK 裁决,而 preflight 对编辑工具恒过本分支,真正拦区外的是工具内部。)
        // R523(挂账 1):preflight 改为传真实 insideCwd 后,此处仍不得带 `&& insideCwd` ——
        // 区外写的拒绝方是工具内部的 resolveInside(报错),若这里因 insideCwd=false 落到
        // ASK,用户先被问一次、批准后照样报错,变成"假询问";保持本分支无条件放行编辑工具,
        // 工具内拒绝的口径与 R519 注释一致。
        if (mode == Mode.ACCEPT_EDITS && EDIT_TOOLS.contains(toolName)) {
            return Verdict.ALLOWED;
        }
        if (toolReadOnly && insideCwd) {
            return Verdict.ALLOWED;
        }
        if ("Bash".equals(toolName) && primaryValue != null && isReadOnlyCommand(primaryValue, cwd)) {
            return Verdict.ALLOWED;
        }
        // ADR-003 round 28 补漏:allow 规则路径也要做复合命令防护,
        // 否则"链式命令免确认"的注入洞会从 allow 规则重新打开
        if (isAllowedByAllowRules(toolName, primaryValue, cwd)) {
            return Verdict.ALLOWED;
        }
        return Verdict.ASK;
    }

    /**
     * allow 规则分支裁决(settings 文件 + 会话记忆),含 Bash 复合命令防护。
     *
     * <p>为什么需要防护:allow 规则匹配的是"整串命令字面量",用户授权
     * {@code Bash(git status*)} 的本意是"可以跑 git status 开头的只读查看",
     * 但 {@code git status && rm -rf /} 同样以它为前缀 —— round 28 修掉的
     * "链式命令免确认"只覆盖了内置只读命令集,allow 规则路径会重新放行。
     * 因此仅对 Bash 工具(其他工具的 primaryValue 是文件路径,不含复合语义):
     * <ul>
     *   <li>含命令替换({@code $(} / 反引号)= 间接执行任意命令,即使规则命中也不放行;</li>
     *   <li>含连接符({@code &&} {@code ||} {@code ;} {@code |} {@code &} 换行)的命令按连接符拆段,
     *       每段单独过规则且不得含重定向,全部命中才 ALLOWED,任一段未命中落到 ASK;
     *       引号内的连接符是参数数据,不参与拆段(R534);</li>
     *   <li>其余(单段命令 / 非 Bash 工具)维持原整串匹配语义不变。</li>
     * </ul>
     *
     * @param toolName     工具名
     * @param primaryValue 规则匹配用主值(Bash 命令串 / 文件路径),可为 null
     * @return true 表示 allow 规则允许放行;false 落到 ASK
     */
    private boolean isAllowedByAllowRules(String toolName, String primaryValue, Path cwd) {
        // 非 Bash 工具的主值是文件路径("a;b/c.txt"是合法文件名),不做复合命令防护
        if (!"Bash".equals(toolName) || primaryValue == null) {
            // R541(P0-1)：路径规则同样按多写法匹配，与 deny 侧对称
            List<String> targets = ruleTargets(toolName, primaryValue, cwd);
            return matchesAny(allowRules, toolName, targets)
                    || matchesIn(sessionAllows, toolName, targets);
        }
        // 命令替换:规则即使命中也放弃放行(宁可错问,不间接执行任意命令)
        if (containsAnyToken(primaryValue, COMMAND_SUBSTITUTION_TOKENS)) {
            return false;
        }
        // 单段命令:整串匹配,但同样要先过重定向检查(审查 §1.2,round 507)。
        // 否则前缀规则 Bash(git status*) 会把 "git status > ~/.bashrc" 当成只读样子放行 ——
        // 规则匹配只看得到命令开头,看不到输出已被改道写盘。复合分支在
        // allSegmentsAllowedByRules 里逐段查的就是同一份 REDIRECT_TOKENS,两处必须一致,
        // 否则"复合堵了、单段漏了"就是同一个洞的两种形态。
        if (!hasCommandConnector(primaryValue)) {
            if (containsAnyToken(primaryValue, REDIRECT_TOKENS)) {
                return false;
            }
            return matchesAny(allowRules, toolName, primaryValue)
                    || matchesIn(sessionAllows, toolName, primaryValue);
        }
        // 复合命令:拆段逐段裁决,全部命中才放行
        return allSegmentsAllowedByRules(primaryValue, toolName);
    }

    /**
     * 复合命令拆段逐段裁决:每段单独命中 allow 规则(且不含重定向)才放行。
     *
     * <p>deny 不在这里查 —— 由 check() 第一阶段的 {@link #anySegmentDenied} 统一逐段
     * 探测并直接 DENIED(先 deny 后 allow,裁决顺序只有一处,不散落)。
     *
     * <p>为什么每段还要查重定向:拆段后 {@code git status > /etc/hosts} 单看是
     * "规则命中的只读样子",但输出已被改道写盘,规则匹配看不到改道目标,落到 ASK。
     * 空段(如 {@code a && && b} 的中间段)视为未命中 —— 畸形命令不享受免确认。
     *
     * @param command  含连接符的整条命令串
     * @param toolName 工具名(恒为 Bash,由调用方保证)
     * @return true 表示每段都被 allow 规则覆盖
     */
    private boolean allSegmentsAllowedByRules(String command, String toolName) {
        for (String segment : commandSegments(command)) {
            String trimmed = segment.strip();
            if (trimmed.isEmpty() || containsAnyToken(trimmed, REDIRECT_TOKENS)) {
                return false;
            }
            if (!matchesAny(allowRules, toolName, trimmed)
                    && !matchesIn(sessionAllows, toolName, trimmed)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 复合命令逐段 deny 探测(round 340):任一段命中 deny 规则即 true。
     *
     * <p>为什么 check() 第一步的整串 deny 探测不到:前缀形态 {@code Bash(git push*)}
     * 匹配的是"整串以 git push 开头",而 {@code git status && git push origin main}
     * 整串开头是 git status —— 只有拆段后才探得到中段/尾段的 deny 命中。
     * 这是"deny 压倒一切"不变量在复合命令上的补全。
     *
     * @param command  含连接符的整条命令串
     * @param toolName 工具名(恒为 Bash,由调用方保证)
     * @return true 表示任一段命中 deny
     */
    private boolean anySegmentDenied(String command, String toolName) {
        for (String segment : commandSegments(command)) {
            String trimmed = segment.strip();
            if (!trimmed.isEmpty() && matchesAny(denyRules, toolName, trimmed)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 是否含<b>会被 shell 解释的</b>连接符(引号内的 {@code &} 是参数数据,不算)。
     *
     * <p>R534 复审:拆分正则不识别引号 —— {@code git commit -m "fix: a & b"} 被切成
     * 两段,第二段匹配不上 {@code Bash(git commit*)} 就从"静默放行"退化为"弹确认";
     * deny 侧更糟,{@code echo "a & rm -rf x"} 的引号内容会被当成独立命令判 DENIED。
     * 方向虽是 fail-safe(多问/误拒),但语义不对:引号里的是数据,不参与命令结构。
     *
     * @param command 待判定命令串
     * @return true 表示存在引号外连接符
     */
    private static boolean hasCommandConnector(String command) {
        String masked = maskQuotedSegments(command);
        return COMMAND_CONNECTOR.matcher(masked != null ? masked : command).find();
    }

    /**
     * 按连接符拆段,引号内的连接符不拆。
     *
     * <p>遮蔽串与原串等长,切点下标直接回落到原串 —— 各段仍是用户原文,
     * 规则匹配看到的不是占位符。引号不配对时退回按原文拆段(宁可多问,不误放行)。
     *
     * @param command 待拆分命令串
     * @return 各段(可能含空段,由调用方判未命中)
     */
    private static List<String> commandSegments(String command) {
        String masked = maskQuotedSegments(command);
        String scan = masked != null ? masked : command;
        List<String> segments = new ArrayList<>();
        int start = 0;
        int i = 0;
        while (i < scan.length()) {
            if (!isConnectorChar(scan.charAt(i))) {
                i++;
                continue;
            }
            segments.add(command.substring(start, i));
            // && / || 是一个连接符:连续字符合并成一个切点,不制造空段
            while (i < scan.length() && isConnectorChar(scan.charAt(i))) {
                i++;
            }
            start = i;
        }
        segments.add(command.substring(start));
        return segments;
    }

    /** 连接符单字符判定 —— 直接查 {@link #CONNECTOR_CHARS},不另维护一份字符列表(R539)。 */
    private static boolean isConnectorChar(char c) {
        return CONNECTOR_CHARS.indexOf(c) >= 0;
    }

    /**
     * 把引号内的字符替换为等长占位符,只留下 shell 真正会解释的字符。
     *
     * <p>转义口径按平台分(与 {@link #containsShellOpaqueChars} 一致):POSIX 下
     * 引号外的 {@code \x} 是字面字符,不开启引号也不当连接符;Windows 下
     * {@code \} 是路径分隔符,不吞后一个字符。双引号内的 {@code \"}(POSIX)与
     * {@code `"}(PowerShell)是转义引号,不结束字符串。
     *
     * @param command 原始命令串
     * @return 等长遮蔽串;引号不配对返回 {@code null}(调用方退回原文口径)
     */
    private static String maskQuotedSegments(String command) {
        StringBuilder masked = new StringBuilder(command.length());
        boolean posixEscapes = !ShellRunner.isWindows();
        char quote = 0;
        for (int i = 0; i < command.length(); i++) {
            char c = command.charAt(i);
            if (quote == 0) {
                if (posixEscapes && c == '\\' && i + 1 < command.length()) {
                    masked.append('\\').append('x'); // 转义后的字符不是结构字符
                    i++;
                } else if (c == '\'' || c == '"') {
                    quote = c;
                    masked.append('x');
                } else {
                    masked.append(c);
                }
                continue;
            }
            if (quote == '"' && c == '\\' && i + 1 < command.length()
                    && command.charAt(i + 1) == '"') {
                masked.append("xx");
                i++;
                continue;
            }
            if (quote == '"' && c == '`' && i + 1 < command.length()
                    && command.charAt(i + 1) == '"') {
                masked.append("xx");
                i++;
                continue;
            }
            if (c == quote) {
                quote = 0;
            }
            masked.append('x');
        }
        return quote == 0 ? masked.toString() : null;
    }

    /**
     * 子串标记扫描:任一标记出现即命中。
     *
     * <p>抽出为方法是因为三处判定共用同一种"包含即危险"的口径
     * ({@link #isReadOnlyCommand} 的危险标记、命令替换、重定向),避免循环体复制粘贴。
     *
     * @param value  待判定字符串
     * @param tokens 危险标记列表
     * @return true 表示包含任一标记
     */
    private static boolean containsAnyToken(String value, List<String> tokens) {
        for (String token : tokens) {
            if (value.contains(token)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 内置只读命令集判定。
     *
     * <p>除首词匹配外,还必须确认整条命令里没有重定向(输入 {@code <} 与输出 {@code >})/
     * 管道 / 连接符 / 命令替换 / 换行 / 破坏性参数 —— 否则 {@code ls && rm -rf /}、
     * {@code echo hi > f}、{@code cat < /etc/passwd} 这类"首词合法、读写面被改道"的命令
     * 会被免确认放行(审查 round 28 修输出方向,round 488 补输入方向)。
     *
     * @param command 待判定的命令串
     * @return true 表示该命令可免确认执行
     */
    public static boolean isReadOnlyCommand(String command) {
        return isReadOnlyCommand(command, null);
    }

    /**
     * 带 cwd 的只读判定(审查批次 4 严重 1 修复):在词法检查之外追加真实路径解析。
     *
     * <p>词法口径(绝对路径 / {@code ~} / {@code ..} / {@code .ssh} 等)看不见符号链接 ——
     * {@code cat link} 里没有 {@code ..} 也没有 {@code /etc/passwd},但 {@code link} 可以是
     * 指向工作区外密钥文件的符号链接,于是只读豁免会把工作区外的内容直接喂给模型。
     * 传入 {@code cwd} 后由 {@link #referencesPathOutsideCwd} 补上这一道;{@code cwd} 为
     * {@code null} 时退化为纯词法判定(保持既有调用方与测试的行为不变)。
     *
     * @param command 待判定的命令串
     * @param cwd     工作目录;{@code null} 表示跳过文件系统解析
     * @return true 表示该命令可免确认执行
     */
    public static boolean isReadOnlyCommand(String command, Path cwd) {
        if (command == null) {
            return false;
        }
        String trimmed = command.strip();
        if (trimmed.isEmpty()) {
            return false;
        }
        // 仅当命令不含任何复合/改写意图标记时,才按首词匹配
        if (containsAnyToken(trimmed, DANGEROUS_TOKENS)) {
            return false;
        }
        // R519(notes/428):引号/变量展开/POSIX 转义让按空白分词的词法判定失真,
        // 两道防线(敏感路径词法 + 真实路径解析)都会被字面与语义的错位绕过
        if (containsShellOpaqueChars(trimmed)) {
            return false;
        }
        // 审查 P1-3:只读命令指向工作区外/敏感路径(绝对路径、~、..、.ssh/.env 等)→ 降级需确认,
        // 否则 cat /etc/passwd、cat ~/.ssh/id_rsa 会在起首词掩护下免确认把密钥喂给模型
        if (referencesSensitivePath(trimmed)) {
            return false;
        }
        // 审查批次 4 严重 1:词法看不穿的符号链接/junction 逃逸,靠真实路径解析补上
        if (referencesPathOutsideCwd(trimmed, cwd)) {
            return false;
        }
        // limit=3:只切出 "命令 子命令 其余",既不丢首词/子命令,也不会把一整条长命令
        // 切成几十段(我们只需要前两个词)
        String[] words = trimmed.split("\\s+", 3);
        String first = words[0];
        if ("git".equals(first)) {
            // git 按子命令判定:仅白名单内的只读子命令可免确认
            if (words.length < 2 || !GIT_READ_ONLY_SUBCOMMANDS.contains(words[1])) {
                return false;
            }
            return !hasGitWriteArg(trimmed);
        }
        return READ_ONLY_COMMANDS.contains(first);
    }

    /**
     * 只读命令是否引用了工作区外/敏感路径(审查 P1-3)。
     *
     * <p>仅对"命令参数"逐词探测,不碰首词(首词走只读白名单):绝对路径(如 {@code /etc/passwd})、
     * Windows 盘符(如 {@code C:/foo})、家目录({@code ~})、父目录({@code ..})或敏感路径段
     * (.ssh/.env/.aws/凭证等)任一命中即视为"把工作区外的内容喂给模型" → 由调用方降级需确认。
     * 保守方向:宁可多问一次,不误放行(与 Read 工具的 PathSafety 对齐)。
     *
     * <p><b>R548(P1):与 {@link #referencesPathOutsideCwd} 共用同一份"剥离候选"逻辑</b>。
     * 此前逐词只看 token 字面,而 {@code --from-file=/etc/hosts} 的词法前缀是 {@code -},
     * 既不以 {@code /} 开头也不含 {@code ../} —— 于是"词法黑名单 + 文件系统补集"
     * 两道防线同时失效(实测 {@code diff --from-file=../outside.txt x.txt} 被判只读)。
     * 现在两处都走 {@link #pathCandidatesOf}:剥出 {@code =} 右侧与短选项粘连值再判。
     */
    private static boolean referencesSensitivePath(String command) {
        String trimmed = command.strip();
        for (String word : trimmed.split("\\s+")) {
            for (String candidate : pathCandidatesOf(word)) {
                if (!candidate.isEmpty() && isSensitivePathToken(candidate)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 单个参数是否指向工作区外/敏感路径(见 {@link #referencesSensitivePath})。 */
    private static boolean isSensitivePathToken(String word) {
        if (word.startsWith("~")) {                        // 家目录(通常在工作区外)
            return true;
        }
        if (word.startsWith("/")) {                        // 类 Unix 绝对路径(工作区外)
            return true;
        }
        if (word.matches("[A-Za-z]:[/\\\\].*")) {           // Windows 盘符绝对路径(工作区外)
            return true;
        }
        if (word.equals("..") || word.startsWith("../") || word.contains("/../")) {
            return true;                                   // 父目录逃逸
        }
        for (String seg : SENSITIVE_READ_SEGMENTS) {
            if (word.contains(seg)) {
                return true;                               // 敏感路径段(凭证/密钥/系统配置文件)
            }
        }
        return false;
    }

    /**
     * git 命令是否带会写盘的参数(审查 round 488)。
     *
     * <p>单独抽出来是因为"子命令只读"不等于"整条命令只读":{@code git diff} 只读,
     * {@code git diff --output=f} 写盘。
     *
     * @param command 已确认首词为 git 且子命令在白名单内的命令串
     * @return true 表示带写盘参数,不应免确认
     */
    private static boolean hasGitWriteArg(String command) {
        for (String word : command.split("\\s+")) {
            if (GIT_WRITE_ARG_EXACT.contains(word)) {
                return true;
            }
            for (String prefix : GIT_WRITE_ARG_PREFIXES) {
                if (word.startsWith(prefix)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * R541(P0-1)：路径类工具的"同一资源的全部合法写法"。
     *
     * <p>为什么需要：规则匹配此前拿模型给的**字面量**直接比对，于是
     * {@code deny: ["Read(./.env)"]} 只能命中 {@code ./.env} 一种写法 —— 而
     * {@code .env} / {@code ././.env} / {@code \.env} / {@code sub/../.env} / 绝对路径
     * 指的是**同一个文件**，官方文档示例（USAGE.md、srs.md、notes/13）的 deny
     * 因此可被模型零确认绕过。deny 取严（多写法都算命中），allow 同样取严
     * （授权 {@code Read(src/a.txt)} 也应覆盖 {@code ./src/a.txt}，两侧口径一致
     * 才不会出现"能绕 deny 却不能走 allow"的不对称）。
     *
     * <p>Bash 主值是命令串不是路径，不参与写法扩展（复合命令另有拆段裁决）。
     */
    static final Set<String> PATH_RULE_TOOLS = Set.of("Read", "Write", "Edit", "Glob", "Grep", "RepoMap");

    static List<String> ruleTargets(String toolName, String primaryValue, Path cwd) {
        if (primaryValue == null) {
            // 主值为 null 时仍要保留“一次匹配机会”，否则**裸工具规则**（allow=["Bash"] 这种
            // 无括号形态，只看工具名）会因为 targets 为空而失效 —— PermissionGateSurvivorTest 抓到了这一点。
            List<String> nullish = new ArrayList<>();
            nullish.add(null);
            return nullish;
        }
        if (cwd == null || !PATH_RULE_TOOLS.contains(toolName)) {
            return List.of(primaryValue);
        }
        List<String> out = new ArrayList<>();
        out.add(primaryValue);
        try {
            Path raw = Path.of(primaryValue);
            Path abs = (raw.isAbsolute() ? raw : cwd.resolve(raw)).normalize();
            if (!out.contains(abs.toString())) {
                out.add(abs.toString());
            }
            Path base = cwd.toAbsolutePath().normalize();
            if (abs.startsWith(base)) {
                String rel = base.relativize(abs).toString();
                if (!out.contains(rel)) {
                    out.add(rel);
                }
                String dotSlash = "./" + rel.replace('\\', '/');
                if (!out.contains(dotSlash)) {
                    out.add(dotSlash);
                }
            }
        } catch (IllegalArgumentException ignored) {
            // 非法路径形态（InvalidPathException 是 IllegalArgumentException 的子类，如 Windows 非法字符）：
            // 只按原字面处理，不崩
        }
        return List.copyOf(out);
    }

    private static boolean matchesAny(List<String> rules, String toolName, List<String> targets) {
        for (String target : targets) {
            if (matchesAny(rules, toolName, target)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesIn(Set<String> rules, String toolName, List<String> targets) {
        for (String target : targets) {
            if (matchesIn(rules, toolName, target)) {
                return true;
            }
        }
        return false;
    }

    /** 顺序敏感的列表扫描:规则按用户书写顺序生效,先命中的先决断(不做"最具体者优先"的隐式排序)。 */
    private static boolean matchesAny(List<String> rules, String toolName, String primaryValue) {
        for (String rule : rules) {
            if (matchRule(rule, toolName, primaryValue)) {
                return true;
            }
        }
        return false;
    }

    /** 会话记忆(Set)扫描:与 {@link #matchesAny} 同语义,只是容器无序 —— 命中即放行,不存在优先级问题。 */
    private static boolean matchesIn(Set<String> rules, String toolName, String primaryValue) {
        for (String rule : rules) {
            if (matchRule(rule, toolName, primaryValue)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 单条规则匹配。规则形态:`Tool` | `Tool(exact)` | `Tool(prefix *)`。
     *
     * <p>{@code primaryValue} 为 null 时,带参数的规则一律判不匹配(而不是当空串处理):
     * 拿不到命令串/路径就无法确认"就是这条规则说的那个操作",放行等于绕过权限。
     *
     * @param rule         规则串;null/空白视为不匹配
     * @param toolName     工具名
     * @param primaryValue 规则匹配用主值(Bash 命令串 / 文件路径),可为 null
     * @return true 表示该规则命中
     */
    static boolean matchRule(String rule, String toolName, String primaryValue) {
        if (rule == null || rule.isBlank()) {
            return false;
        }
        // R453(G80):工具名大小写不敏感——bash(...)/Bash(...)/BASH(...) 同义,
        // 用户手写 settings.json 时拼写随意不应让规则失效。
        int paren = rule.indexOf('(');
        if (paren < 0) {
            return rule.strip().equalsIgnoreCase(toolName);
        }
        if (!rule.substring(0, paren).strip().equalsIgnoreCase(toolName)) {
            return false;
        }
        if (primaryValue == null) {
            return false;
        }
        // 缺右括号时 lastIndexOf 返回 -1,substring(paren+1,-1) 会抛
        // StringIndexOutOfBoundsException。用户手改 settings.json 少写一个括号就会
        // 让每次工具调用崩溃,故形态非法直接判不匹配(审查 round 28 修复)。
        int close = rule.lastIndexOf(')');
        if (close < paren) {
            return false;
        }
        String spec = rule.substring(paren + 1, close);
        // 正则规则(notes/43 D1):spec 以 / 开头且以 / 结尾且长度>2(至少一个字符夹在 // 中间)
        // → 对主值做正则匹配。空正则(//)不启用(否则空 pattern 匹配一切,notes/43 测试暴露)。
        // 非法正则编译失败 → 不匹配(同缺右括号防护,不崩,notes/43 D2)。
        // R453(G80):spec 大小写语义按工具分——deny 是压倒一切的安全底线,而 Windows
        // shell(PowerShell/cmd)命令名不区分大小写,`Bash(Remove-Item *)` 挡不住
        // `remove-item` 等于没有;非 Bash 工具(Read/Edit/...)的值是文件路径,
        // 在 Linux 上大小写有语义,误放开路径规则比让规则失效更危险 → 保持敏感。
        boolean bash = toolName.equalsIgnoreCase("Bash");
        // R541(P1-6)：正则形态先让路（其中的 * 是正则量词，不是非法信号）
        if (isMalformedWildcard(spec)) {
            warnMalformedRule(rule);
        }
        if (spec.startsWith("/") && spec.endsWith("/") && spec.length() > 2) {
            String regex = spec.substring(1, spec.length() - 1);
            try {
                int flags = bash ? java.util.regex.Pattern.CASE_INSENSITIVE : 0;
                // R517(整体审查):全串 matches,不是 find。find 是任意位置子串命中 ——
                // `Bash(/git (status|diff)/)` 会把 "rm -rf build # git status" 这种
                // "模式出现在注释/参数中部"的命令也放行(免确认执行任意命令)。
                // notes/43 D4 的原始设计就是 Pattern.matches;想匹配中部请显式写 `.*` 前缀。
                return java.util.regex.Pattern.compile(regex, flags).matcher(primaryValue).matches();
            } catch (java.util.regex.PatternSyntaxException e) {
                return false;
            }
        }
        if (spec.endsWith("*")) {
            String prefix = spec.substring(0, spec.length() - 1);
            return bash
                    ? primaryValue.regionMatches(true, 0, prefix, 0, prefix.length())
                    : primaryValue.startsWith(prefix);
        }
        return bash ? primaryValue.equalsIgnoreCase(spec) : primaryValue.equals(spec);
    }

    /** 已告警过的非法规则（每条只提示一次，避免每次工具调用刷屏）。 */
    private static final Set<String> WARNED_RULES = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * R541(P1-6)：`*` 出现但不在结尾（且不是正则形态）——这类规则只会落到 equals 分支，
     * 永远匹配不上。提为包内纯函数是为了把“什么算非法”钉在测试里（捕获 stderr 在
     * 并行执行下会互相干扰，不适合做断言）。
     */
    static boolean isMalformedWildcard(String spec) {
        return spec != null && spec.indexOf('*') >= 0 && !spec.endsWith("*") && !spec.startsWith("/");
    }

    /**
     * R541(P1-6)：`*` 不在结尾的规则形态（如 {@code Read(*.env)}、{@code Bash(git * status)}）
     * 只会落到最后的 equals 分支 —— 永不命中，deny 侧等于没写而用户毫无提示。
     * 与 R451 口径一致：“规则悄悄不生效比报错更坑”，故打一行告警并给出可用写法。
     */
    private static void warnMalformedRule(String rule) {
        if (WARNED_RULES.add(rule)) {
            System.err.println("[警告] 权限规则的 * 不在结尾，该规则永不生效（deny 写了等于没写）: " + rule
                    + " —— 前缀请写 Bash(git *)，中间通配请改正则形态 Bash(/git .* status/)");
        }
    }
}