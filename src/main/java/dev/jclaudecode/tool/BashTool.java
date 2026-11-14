package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Bash 工具(FR-10 / ADR-003):在项目目录执行命令,输出 stdout/stderr/退出码;
 * 默认超时 120s(上限 600s,超长命令请显式传 timeout;notes/29),输出上限 30k 字符
 * (截断并标注),不硬塞上下文(FR-17)。
 *
 * 执行说明:每命令独立进程(官方口径,notes/04 §3);env 不跨命令(每次新进程,天然满足);
 * 会话级 cd 状态由 loop 维护 ToolContext.cwd,本工具不感知。
 *
 * 协作:{@link ShellRunner} 负责平台命令行与输出字符集,{@link PermissionGate#isReadOnlyCommand(String)}
 * 负责在执行前判定是否免确认(本工具 destructive=false,写命令由交互层询问),
 * 最终文本经 {@link TruncateService} 统一截断后回填模型。
 */
public final class BashTool implements Tool {

    public static final String NAME = "Bash";
    /** 默认超时:官方 BASH_DEFAULT_TIMEOUT_MS = 2 分钟(notes/29)。 */
    public static final long DEFAULT_TIMEOUT_MS = 120_000;
    /** 超时上限:官方 BASH_MAX_TIMEOUT_MS = 10 分钟(notes/29 D1);env 可覆盖。 */
    public static final long MAX_TIMEOUT_MS = 600_000;
    /** 单条流(stdout / stderr 各自计算)的字符上限;超出部分丢弃并标注,不硬塞上下文(FR-17)。 */
    public static final long DEFAULT_MAX_OUTPUT_CHARS = 30_000;

    /** env 双界(notes/29 D2):覆盖默认与上限;上限 < 默认时以默认为准(官方语义)。 */
    static long defaultTimeoutMs() {
        return envLong("JCC_BASH_DEFAULT_TIMEOUT_MS", DEFAULT_TIMEOUT_MS);
    }

    /** 生效的超时上限;环境变量把上限配得比默认值还小时以默认值为准(避免配置手误导致命令立刻超时)。 */
    static long maxTimeoutMs() {
        long max = envLong("JCC_BASH_MAX_TIMEOUT_MS", MAX_TIMEOUT_MS);
        long def = defaultTimeoutMs();
        return Math.max(max, def); // 有效上限 = max(MAX, DEFAULT)(notes/29 官方)
    }

    /**
     * Windows 判定。杀树的平台口径已抽到 {@link dev.jclaudecode.ProcessTree}(它有自己的
     * 判定,与这里同规则);本字段保留是因为 {@code BashProcessTreeTest} 用它做平台门控
     * ({@code assumeTrue(BashTool.IS_WINDOWS)}),删掉会连带改测试。
     *
     * <p>{@code toLowerCase} 必须指定 {@link Locale#ROOT}:与 {@link ShellRunner#isWindows()}
     * 同口径。缺省 Locale 在土耳其语区会把 {@code "WINDOWS"} 转成 {@code "wındows"}(无点 i),
     * 不含 "win" → 误判为非 Windows → 跳过 {@code taskkill /T /F} 树杀,孙进程残留(即 R452
     * 要解决的问题在此口径下复发)。
     */
    static final boolean IS_WINDOWS =
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");

    /**
     * R452(G79):级联终止整棵进程树。此前只 {@code destroy} 直接子进程(sh/powershell 包装层),
     * 命令再 spawn 的孙进程({@code npm run dev}、{@code mvn test}、后台服务)不会被波及——
     * 它们持有管道写端、占用端口与文件锁,是"超时后环境变脏"的根源(代码注释自认的缺陷)。
     *
     * <p>杀树的平台口径已抽到 {@link dev.jclaudecode.ProcessTree#killTree(Process)}
     * (Windows 走 {@code taskkill /T /F},其余平台自底向上 {@code descendants()});
     * 这里只保留 Bash 自己的等待策略:2 秒内不退出就强杀,再等 5 秒收尸。
     * 被保护进程维持既有语义:exitCode 记 -1 并在输出里如实标注。
     */
    private static void killProcessTree(Process process) {
        dev.jclaudecode.ProcessTree.killTree(process);
        try {
            if (!process.waitFor(2, TimeUnit.SECONDS)) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                process.waitFor(5, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
        }
    }

    /**
     * R462:按 pid 杀进程树(后台任务 /tasks kill 用)。当前进程不可用时静默返回。
     * 审查修复:Windows 下 {@code ProcessHandle.destroy} 只能杀直接子进程(sh/powershell
     * 包装层),孙进程会残留占端口/占锁——正是 R452 立项解决的问题,故与前台超时路径
     * {@link #killProcessTree} 统一口径:Windows 先 {@code taskkill /T /F} 树杀,
     * 再走 JVM 级联兜底。两者现在共用 {@link dev.jclaudecode.ProcessTree#killTree(long)},
     * 口径只有一处实现。
     */
    public static void killProcessTreeByPid(long pid) {
        dev.jclaudecode.ProcessTree.killTree(pid);
    }

    /**
     * 读取环境变量的数值配置;缺失、空白、非数字或非正数一律回退默认值 —— 环境变量是
     * 用户手改的外部输入,不能让它把工具变成不可用状态。
     *
     * @param name     环境变量名
     * @param fallback 读不到(或非法)时的取值
     * @return 解析出的正数,否则 fallback
     */
    private static long envLong(String name, long fallback) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            long parsed = Long.parseLong(value.strip());
            return parsed > 0 ? parsed : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /**
     * @return 本工具的契约:必填 {@code command},可选 {@code timeout} / {@code description};
     *         readOnly=false、destructive=false(是否免确认交给 PermissionGate 按命令内容判定)
     */
    @Override
    public ToolSpec spec() {
        ObjectNode properties = JsonNodeFactory.instance.objectNode();
        ObjectNode command = properties.putObject("command");
        command.put("type", "string");
        command.put("description", "要执行的 shell 命令。只读命令(ls/cat/grep/…)免确认;写操作会先征求同意。");
        ObjectNode timeout = properties.putObject("timeout");
        timeout.put("type", "integer");
        timeout.put("description", "超时(毫秒),默认 " + defaultTimeoutMs() + ",上限 " + maxTimeoutMs()
                + "(环境变量 JCC_BASH_DEFAULT_TIMEOUT_MS / JCC_BASH_MAX_TIMEOUT_MS 可覆盖;"
                + "长时间命令请显式传大值,如 300000)");
        ObjectNode description = properties.putObject("description");
        description.put("type", "string");
        description.put("description", "这条命令在做什么(给人看的说明)");
        ObjectNode background = properties.putObject("background");
        background.put("type", "boolean");
        background.put("description", "true = 后台执行:立即返回任务号与日志路径,不受 timeout 约束;"
                + "适用于长时间运行的测试/构建/服务。稍后 Read 日志查看进度。");

        ObjectNode parameters = JsonNodeFactory.instance.objectNode();
        parameters.put("type", "object");
        parameters.set("properties", properties);
        parameters.putArray("required").add("command");
        return new ToolSpec(NAME,
                "在 shell 中执行命令(工作目录:项目根)。输出包含 stdout/stderr 与退出码;超时或输出过大会被截断标注;"
                        + "长命令传 background:true 转后台,立即返回任务号与日志路径。",
                parameters, false, false);
    }

    /**
     * 在 {@code ctx.cwd()} 下执行一条 shell 命令,回传 stdout / stderr / 退出码。
     *
     * <p>前置条件:{@code command} 必须非空白,否则抛 {@link ToolException};
     * 命令串不解析结构,整串交给 {@link ShellRunner} 选定的平台 shell 解释。
     *
     * <p>边界行为:{@code timeout} 缺失或 &lt;= 0 时取 {@link #defaultTimeoutMs()};
     * 请求值超过 {@link #maxTimeoutMs()} 时被夹到上限。超时后先 {@code destroy}
     * 再 {@code destroyForcibly} 兜底;若进程仍存活(Windows 孙进程常见),退出码记为 -1
     * 而不是调用 {@code exitValue()}(后者会抛未检查异常炸掉整个回合)。
     * stdout/stderr 各自超过 {@link #DEFAULT_MAX_OUTPUT_CHARS} 时截断并标注。
     *
     * @param ctx   工具上下文,提供工作目录
     * @param input 模型入参:{@code command}(必填)、{@code timeout}(毫秒,可选)、
     *              {@code description}(给人看的说明,可选,本方法不消费)
     * @return 形如 {@code $ cmd / [stdout] / [stderr] / [exit N]} 的文本结果,末尾已统一截断
     * @throws ToolException      command 为空
     * @throws IOException        进程启动或流读取失败
     * @throws InterruptedException 等待进程结束或汇流线程时被中断
     */
    @Override
    public ToolResult invoke(ToolContext ctx, JsonNode input)
            throws ToolException, IOException, InterruptedException {
        String command = input.path("command").asText("");
        if (command.isBlank()) {
            throw new ToolException("command 不能为空。");
        }
        // 后台模式(notes/374,阶段十 G59):长命令立即返回任务号+日志路径,
        // 不受 timeout 约束;成败由日志判断(登记簿不捕获后台进程的退出码)
        if (input.path("background").asBoolean(false)) {
            return ToolResult.of(new BackgroundTasks(ctx.cwd()).start(command));
        }
        // (R538 清理)此处原有"description 空值回填/超长截断后写回 input 节点"的逻辑
        // (notes/60 D1/D2)—— 但写回无任何消费者:observer.onToolStartWithId 在 invoke
        // 之前就拿到了原始 input,PostToolUse hook 只收 (name,id,success,outcome),
        // 测试也无断言;它还是共享节点变异(非 ObjectNode 节点强转即 CCE → is_error)。
        // 规整语义随写回一并移除;将来 UI 若要展示 description,应从调用参数另走通道。
        // 生效超时 = min(requested(>0) ?: 默认, 上限);超上限被截断并提示(notes/57 D1/D2)
        long requested = input.path("timeout").isIntegralNumber() && input.path("timeout").asLong() > 0
                ? input.path("timeout").asLong()
                : defaultTimeoutMs();
        long timeoutMs = Math.min(requested, maxTimeoutMs());
        // 超限截断提示(notes/57 D1/D2):requested > 上限时记录原值供提示用
        long originalRequested = requested;

        ProcessBuilder pb = ShellRunner.newProcess(command, ctx.cwd());
        pb.redirectErrorStream(false);
        long startMs = System.currentTimeMillis();
        Process process = pb.start();
        // 必须立刻关闭子进程 stdin:默认 Redirect.PIPE 时 Java 端持有写端且不关闭,
        // 任何读 stdin 的命令(cat / sort / python -i / read)都会阻塞到超时被杀
        // (审查 round 28 修复)。
        try {
            process.getOutputStream().close();
        } catch (IOException e) {
            // 子进程已退出时关闭 stdin 失败,无需处理
        }

        Charset charset = ShellRunner.outputCharset();
        StreamCapture out = new StreamCapture(process.getInputStream(), charset);
        StreamCapture err = new StreamCapture(process.getErrorStream(), charset);
        // 两个流必须用两条线程并发排空:任一管道缓冲区被写满而没人读,子进程会阻塞在
        // write 上,即使另一端还有空间 —— 顺序读先 out 后 err 会死锁在 stderr 满的场景
        Thread outThread = new Thread(out, "bash-stdout");
        Thread errThread = new Thread(err, "bash-stderr");
        outThread.setDaemon(true);
        errThread.setDaemon(true);
        outThread.start();
        errThread.start();

        boolean finished;
        try {
            finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException cancelled) {
            // R505:ESC 取消 —— 此前 InterruptedException 直接上抛:上层按"被中断"
            // 整批丢弃,而 killProcessTree 永远执行不到,命令进程树继续在后台裸奔
            // (挂 30s 的命令会一直跑完)。现在:级联杀树(与超时同口径 taskkill /T /F)、
            // 有界汇流、返回可读取消结果。不保留中断标记 —— 取消语义由 loop 的
            // cancelRequested 接管,保留会让 runOnce 顶部的 isInterrupted 检查把
            // 下一轮误判成"用户中断"。
            killProcessTree(process);
            try {
                outThread.join(2000);
                errThread.join(2000);
            } catch (InterruptedException ignored) {
                // 二次打断:进程树已终止,取消路径不再向外传播
            }
            String cmdDisplay = truncateCommandForDisplay(command);
            return ToolResult.of("$ " + cmdDisplay + "\n[已取消] 命令被用户中断(ESC),进程树已终止,"
                    + "未产生退出码。");
        }
        boolean timedOut = false;
        if (!finished) {
            timedOut = true;
            // 清理加固(notes/29 D3 → R452 升级):级联终止整棵进程树,
            // 不再只杀 sh/powershell 包装层(孙进程此前会残留占端口/占锁)
            killProcessTree(process);
        }
        // 耗时统计(notes/82 D2):capture end time for output
        long endMs = System.currentTimeMillis();

        // 带上限地等待汇流线程:脱离控制的子进程(守护进程/被强杀失败的孙进程)可能一直
        // 持有管道写端,无限 join 会让本回合永久卡死;宁可丢掉尾部输出也要保证工具能返回
        outThread.join(2000);
        errThread.join(2000);

        // 强杀后进程仍可能存活(Windows 孙进程 / 被保护进程),此时 exitValue()
        // 抛 IllegalThreadStateException(未检查),会穿透 AgentLoop 炸掉整个回合。
        int exitCode = process.isAlive() ? -1 : process.exitValue();
        StringBuilder content = new StringBuilder();
        // 命令摘要(notes/72 D1 + notes/100):长命令截断到 50 字符,用 ASCII '...'
        String cmdDisplay = truncateCommandForDisplay(command);
        content.append("$ ").append(cmdDisplay).append('\n');
        // footer 先行装配(round 340):退出码/耗时/超时提示是模型判断成败的依据,
        // 输出超预算时被裁的只能是 stdout/stderr 块,footer 恒保留
        StringBuilder footer = new StringBuilder();
        footer.append("\n[exit ").append(exitCode);
        String desc = exitDescription(exitCode);
        if (!desc.isEmpty()) {
            footer.append(" ").append(desc);
        }
        footer.append(']');
        // 耗时统计(notes/82 D2):append timing to output
        long durationMs = endMs - startMs;
        footer.append(" [耗时 ").append(durationMs).append("ms]");
        // 超限截断提示(notes/57 D1/D2):requested > 上限时告知模型
        if (originalRequested > maxTimeoutMs()) {
            footer.append("\n[提示] timeout 已从 ").append(originalRequested)
                    .append("ms 截断到 ").append(timeoutMs).append("ms(上限)");
        }
        if (timedOut) {
            // 含生效上限提示(notes/29 D5),便于模型下次调参;前缀统一 [超时](notes/181 D1)
            footer.append("\n[超时] 命令执行超过 ").append(timeoutMs / 1000.0).append("s(")
                    .append(timeoutMs).append("ms)未完成,已被终止;"
                    + "上限为 ").append(maxTimeoutMs()).append("ms,可传更大 timeout 重试");
            // 超时与 token 无关说明(notes/82 D1)
            footer.append("\n[注意:命令超时与 token 预算无关,仅与执行时间相关]");
            if (process.isAlive()) {
                footer.append("\n[警告] 进程未能终止,可能仍在后台运行");
            }
        }
        // stdout/stderr 块在装配期按总预算裁剪(round 340 修复双层截断口径冲突):
        // 单流上限(DEFAULT_MAX_OUTPUT_CHARS)只防捕获内存膨胀;此前 TruncateService 又对
        // 全文按同一 30k 兜底截断,stdout 截满时 [exit N]/[stderr] 落在切点后被整体丢弃,
        // 模型永远看不到高输出命令的退出码。现在总预算在装配期分配:footer 恒保留,
        // 超预算先砍 stdout 再砍 stderr,末尾的 TruncateService 仅作防御性兜底(常态为 no-op)。
        String outBlock = out.text.isEmpty() ? ""
                : "\n[stdout]\n" + out.text + (out.truncated ? "\n[stdout 超长已截断]" : "");
        String errBlock = err.text.isEmpty() ? ""
                : "\n[stderr]\n" + err.text + (err.truncated ? "\n[stderr 超长已截断]" : "");
        int budget = outputBudget(TruncateService.DEFAULT_MAX_CHARS, content.length(), footer.length());
        if (outBlock.length() + errBlock.length() > Math.max(budget, 0)) {
            int share = Math.max(budget, 0) / 2;
            int outBudget = Math.min(outBlock.length(), share);
            int errBudget = Math.min(errBlock.length(), share);
            // 一方没占满的配额让给另一方
            int leftover = Math.max(budget, 0) - outBudget - errBudget;
            if (outBlock.length() > outBudget) {
                int extra = Math.min(leftover, outBlock.length() - outBudget);
                outBudget += extra;
                leftover -= extra;
            }
            if (errBlock.length() > errBudget) {
                errBudget += Math.min(leftover, errBlock.length() - errBudget);
            }
            outBlock = keepHead(outBlock, outBudget, "[stdout 已按总预算截断,退出码与错误输出已保留]");
            errBlock = keepHead(errBlock, errBudget, "[stderr 已按总预算截断]");
        }
        content.append(outBlock).append(errBlock).append(footer);
        return ToolResult.of(TruncateService.truncate(content.toString(), 0).content());
    }

    /**
     * 命令摘要的展示截断（R548/P2）：超 50 字符时保留头部并以 ASCII {@code ...} 收尾。
     *
     * <p><b>为什么不用裸 {@code substring(0, 50)}</b>：命令串可以含 emoji（用户或模型写的
     * 路径/分支名/提交信息），按 char 下标切会把代理对劈成半个高位代理 —— 这段文本会作为
     * {@code tool_result} 落盘并再次序列化发给模型，届时被替换符兜掉，模型看到的是乱码。
     * 与 {@code TruncateService.safeCut} 同口径，只是收尾用 ASCII 而非省略号
     * （命令摘要进的是纯文本结果块，ASCII 更稳妥）。
     *
     * @param command 原始命令串
     * @return 不超过 50 字符的展示用摘要
     */
    private static String truncateCommandForDisplay(String command) {
        if (command.length() <= 50) {
            return command;
        }
        return TruncateService.safeCut(command, 50) + "...";
    }

    /**
     * 挂账 6.4:留给 stdout/stderr 的预算下界(字符)。
     *
     * <p>总上限若被调小到连命令摘要 + footer 都装不下,{@code budget} 会变负,
     * {@code Math.max(budget, 0)} 把两层截断一起归零 —— 输出全丢、模型只看得到 footer。
     * 这个下界保证"至少保留 N 字符 stdout"的语义不随上限调整而消失。
     */
    static final int MIN_OUTPUT_BUDGET = 1024;

    /**
     * 装配期分配给 stdout/stderr 的总预算(round 340):从总上限里扣掉命令摘要与 footer。
     *
     * <p>抽成包级方法,是为了让"预算口径"能被单测直接钉住 —— 这段逻辑原先内联在结果
     * 装配里,只有真跑一次 Bash 子进程才能观察到,而触发它的边界条件(总上限被调小)
     * 在测试里没法从外部注入。
     *
     * <p><b>挂账 6.4:为什么要有下界</b>。原先 {@code budget} 无下界,下游三处
     * {@code Math.max(budget, 0)} 只保证"不为负":一旦将来把
     * {@link TruncateService#DEFAULT_MAX_CHARS} 调小到连 content + footer 都装不下,
     * budget 归零 → {@code share} 与 {@code leftover} 全为 0 → 两层截断把 stdout/stderr
     * 一起砍光,模型只看得到 footer。下界钉住"至少保留 N 字符 stdout"这一语义,
     * 让它不随上限调整而消失;常态(30k)下 {@code Math.max} 不生效,行为不变。
     *
     * @param maxChars   总输出字符上限
     * @param contentLen 已装配的命令摘要长度
     * @param footerLen  退出码/耗时/超时提示等恒保留块的长度
     * @return 留给 stdout/stderr 的字符预算;恒不小于 {@link #MIN_OUTPUT_BUDGET}
     */
    static int outputBudget(long maxChars, int contentLen, int footerLen) {
        return (int) Math.max(MIN_OUTPUT_BUDGET, maxChars - contentLen - footerLen);
    }

    /**
     * 保留块头部并把总长裁到 {@code cap} 以内(round 340):超出时丢弃尾部并附标注。
     *
     * <p>为什么保头弃尾:命令输出的问题多出现在前半段(启动横幅、首条报错),
     * 与 {@link TruncateService} 的保头口径一致。
     *
     * @param block  形如 {@code "\n[stdout]\n<文本>"} 的装配块
     * @param cap    允许保留的最大字符数
     * @param marker 截断标注(计入 cap 预算)
     * @return 未超限原样返回;超限返回"头部 + 换行 + 标注"
     */
    private static String keepHead(String block, int cap, String marker) {
        if (block.length() <= cap) {
            return block;
        }
        int keep = Math.max(0, cap - marker.length() - 1);
        // R542(P2-4)：安全截断，不把代理对劈开（命令输出常含 emoji/多语字节）
        return TruncateService.safeCut(block, keep) + "\n" + marker;
    }

    /**
     * 带字符上限的子进程输出捕获(一个实例对应一条流,跑在独立线程上)。
     *
     * <p>不变量:{@code text} / {@code truncated} 只被自己的那一条捕获线程写;主线程在
     * {@code join(2000)} <b>成功返回</b>(线程已终止)后读才有 happens-before 保证。但
     * join 是有界的——超时返回后捕获线程可能仍在追加(守护孙进程持有管道写端),而
     * 超时场景恰恰最需要已捕获的部分输出。因此容器用线程安全的 {@link StringBuffer}
     * (append/length/toString 均同步),{@code truncated} 用 volatile:最坏情况是读到
     * 一份"稍旧但完整"的快照,不会像 {@code StringBuilder} 那样在并发 append+read 下
     * 抛 {@code ArrayIndexOutOfBoundsException} 或交出损坏内容。
     *
     * <p>R520(notes/429):解码改用 {@link java.io.InputStreamReader} 增量解码。此前每个
     * 8KB 字节块独立 {@code new String(bytes, charset)},多字节字符(GBK/UTF-8)恰好
     * 跨块边界时会被劈成两半、各自解码成替换符 U+FFFD —— 8KB 边界随输出长度周期性
     * 出现,等于给中文输出(ShellRunner 特意选 native.encoding 就是为了它)埋了固定
     * 几率的乱码点。Reader 在内部缓存跨块的半字符;坏字节按 JCC 整体口径替换为
     * U+FFFD 而不是抛异常。30k 截断同理:超限丢弃发生在<b>解码后的字符</b>上,
     * 截断点不再劈开字符。类与取值方法为包私有(测试接缝,同 setAuditFileForTest 先例)。
     */
    static final class StreamCapture implements Runnable {
        private final java.io.Reader reader;
        private final StringBuffer text = new StringBuffer();
        private volatile boolean truncated;

        StreamCapture(InputStream in, Charset charset) {
            this.reader = new java.io.InputStreamReader(in, charset);
        }

        /** 已捕获文本(仅测试用;生产路径读 join 之后的快照,见类注释)。 */
        String capturedText() {
            return text.toString();
        }

        /** 是否发生截断(仅测试用)。 */
        boolean truncated() {
            return truncated;
        }

        @Override
        public void run() {
            try (reader) {
                char[] buffer = new char[4096];
                int read;
                while ((read = reader.read(buffer)) != -1) {
                    if (text.length() >= DEFAULT_MAX_OUTPUT_CHARS) {
                        truncated = true;
                        // 继续排空输入,避免子进程因管道写满而阻塞
                        continue;
                    }
                    int room = (int) Math.min(read, DEFAULT_MAX_OUTPUT_CHARS - text.length());
                    text.append(buffer, 0, room);
                    if (read > room) {
                        truncated = true;
                    }
                }
            } catch (IOException ignored) {
                // 进程被杀时的读错误无需处理
            }
        }
    }

    /**
     * 常见退出码的可读描述(notes/48 D1/D2):仅覆盖高频码(0/1/2/126/127/130/137/255);
     * 其余码返回空串(不追加描述,避免噪音)。
     * 语义基于 POSIX/Linux/macOS 通用约定。
     */
    static String exitDescription(int code) {
        return switch (code) {
            case 0 -> "";
            case 1 -> "(命令内部错误)";
            case 2 -> "(误用-shell 命令)";
            case 126 -> "(命令不可执行——权限不足)";
            case 127 -> "(命令未找到——拼写错误或未安装)";
            case 130 -> "(被 Ctrl+C 中断——SIGINT)";
            case 137 -> "(被强制终止——SIGKILL/超时强杀)";
            case 255 -> "(SSH 连接失败或退出码超出范围)";
            default -> "";
        };
    }
}
