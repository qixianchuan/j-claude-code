package dev.jclaudecode.mcp;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * stdio 传输(notes/15 §3):以子进程为服务端,stdin 写请求、stdout 读响应。
 *
 * <p>设计取舍:
 * <ul>
 *   <li><b>stderr 继承终端</b>(ADR-006):子进程的日志直接打到用户屏幕上。
 *       代价是它与 Agent 自己的输出混在一起,但 MCP server 启动失败时,这条日志
 *       往往是唯一的线索,可读性收益大于混杂成本。</li>
 *   <li><b>关闭时先 {@code destroy}、3 秒不退出再 {@code destroyForcibly}</b>:
 *       给 server 一个体面退出的窗口(例如 flush 状态、关数据库连接);
 *       超时则强杀,避免一个卡住的子进程拖住整个 CLI 退出。</li>
 *   <li><b>{@code receiveLine} 直接抛异常而不是返回 {@code null}</b>:
 *       stdout 关闭等价于"server 进程没了",这是一个需要立刻上报给用户的终态,
 *       没有"重试"的价值(契约允许两种表达,见 {@link Transport#receiveLine()})。</li>
 *   <li><b>环境变量净化</b>(审查 §2.2,round 489):默认继承父进程环境会把
 *       {@code ANTHROPIC_API_KEY} 等凭据交给仓库 {@code .mcp.json} 指定的任意命令,
 *       故按 {@link McpProcessEnv} 剥除机密变量(只留名字,值从不打印)。
 *       确有需要时用 {@code JCC_MCP_PASS_ENV} 显式放行。</li>
 * </ul>
 *
 * <p>协作方:由 {@link Transports} 按 {@code McpConfig.Server} 的 command 创建,
 * 交给 {@link JsonRpcClient} 驱动,再被 {@code McpClient} 用于握手。
 */
public final class StdioTransport implements Transport {

    private final Process process;
    private final BufferedWriter writer;
    private final BufferedReader reader;
    /** reader.close 是否已交给收尾线程(幂等:多次 close 不重复起线程;超时后也不重试)。 */
    private final java.util.concurrent.atomic.AtomicBoolean readerCloseStarted =
            new java.util.concurrent.atomic.AtomicBoolean();

    /**
     * 关闭 reader 的有界等待上限(毫秒,第 18 批 §1.1 8.4 / §3.3 决策②)。
     *
     * <p>异常拓扑下 {@code reader.close()} 会去抢 {@code BufferedReader} 内部锁,而读线程
     * 仍阻塞在 {@code ReadFile} 上(Windows 父进程先死、孙进程 reparent 后仍持有 stdout
     * 管道写端) → 无限等待、CLI 退不出。这里把 {@code reader.close()} 交给虚拟线程并至多等
     * {@value #READER_CLOSE_TIMEOUT_MS}ms:超时即放弃等待,{@code close()} 本体有界返回;
     * 虚拟线程不阻止 JVM 退出,孙进程退出后自然收尾。决策②已书面接受该异常拓扑 ~90% 捕获率。
     */
    static final long READER_CLOSE_TIMEOUT_MS = 2_000L;

    /**
     * 通道是否已失效(审查 §2.9):读超时/被中断后置位,此后 {@link #receiveLine()} 直接报错。
     * 用 AtomicBoolean 是因为 {@link #close()} 可能在另一个线程被调用。
     */
    private final java.util.concurrent.atomic.AtomicBoolean broken =
            new java.util.concurrent.atomic.AtomicBoolean();

    /**
     * 启动服务端子进程并接管它的 stdio。
     *
     * @param command 完整命令行(首元素为可执行文件),原样交给 {@link ProcessBuilder}
     * @throws IOException 进程无法启动(可执行文件不存在、无权限等)
     */
    public StdioTransport(List<String> command) throws IOException {
        this(command, System.getenv());
    }

    /**
     * 测试/预演接缝:显式指定父进程环境。
     *
     * @param command   完整命令行
     * @param parentEnv 父进程环境(生产走 {@link System#getenv()})
     * @throws IOException 进程无法启动
     */
    public StdioTransport(List<String> command, Map<String, String> parentEnv) throws IOException {
        this(command, parentEnv, System.getenv("JCC_MCP_PASS_ENV"));
    }

    /**
     * 完整接缝:父进程环境与放行清单都显式给定(单元测试要求完全确定性)。
     *
     * @param command   完整命令行
     * @param parentEnv 父进程环境
     * @param passList  {@code JCC_MCP_PASS_ENV} 原始取值;null 表示无放行
     * @throws IOException 进程无法启动
     */
    public StdioTransport(List<String> command, Map<String, String> parentEnv, String passList)
            throws IOException {
        // 服务端日志透传到用户终端,便于诊断(ADR-006)
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.redirectError(ProcessBuilder.Redirect.INHERIT);
        // 关键一步:替换(而非追加)子进程环境,把机密变量挡在里面
        builder.environment().clear();
        builder.environment().putAll(McpProcessEnv.childEnvironment(parentEnv, passList));
        List<String> stripped = McpProcessEnv.strippedNames(parentEnv, passList);
        if (!stripped.isEmpty()) {
            System.err.println("[提示] 已从 MCP 子进程环境剥除 " + stripped.size()
                    + " 个机密变量(只列名字): " + String.join(", ", stripped)
                    + " —— 需要传给 server 时用 JCC_MCP_PASS_ENV=<名字> 显式放行");
        }
        this.process = builder.start();
        this.writer = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
        this.reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
    }

    /**
     * 写一行 JSON-RPC 并立即 flush。
     *
     * <p>必须 flush:对端进程正阻塞在 stdin 上等完整一行,若留在 BufferedWriter 里,
     * 请求永远不会发出,表现为"调用工具后永久挂起"。
     *
     * @param jsonLine 单行 JSON-RPC 文本,不含换行符(换行由本方法补)
     * @throws IOException 管道已断开,即子进程已退出
     */
    @Override
    public synchronized void send(String jsonLine) throws IOException {
        writer.write(jsonLine);
        writer.newLine();
        writer.flush();
    }

    /**
     * 阻塞读子进程 stdout 的一行。
     *
     * <p>本实现不返回 {@code null}:stdout 关闭意味着进程已退出,这里直接抛
     * {@link IOException} 把这个终态报上去(契约允许两种表达,见 {@link Transport#receiveLine()})。
     *
     * <p><b>读超时 / 被中断后本传输永久失效</b>(审查 §2.9,round 490;§8.2):两者都只意味着
     * "调用方不等了",那个读线程仍阻塞在 {@code readLine()} 上。若放任不管,下一次
     * {@code receiveLine} 会再起一个线程读<b>同一个</b> {@code BufferedReader} —— 两个线程
     * 并发读同一非线程安全的 reader 会交错、丢行,下一条响应还可能被废弃线程吃掉,
     * 通道<b>永久性错乱</b>。故两条出口共用 {@link #markBrokenAndClose()} 置失效位并关流
     * (关流会让阻塞中的 readLine 抛异常,线程自然退出),后续调用直接报错而不是继续污染通道。
     *
     * <p>本方法 {@code synchronized}:同一时刻只允许一个读线程,从传输层再兜一道。
     *
     * @return 一行 JSON-RPC 响应文本,不含行尾换行符
     * @throws IOException 子进程 stdout 已关闭(进程退出)、读取出错、读超时,
     *                     或本传输已因上次读超时失效
     */
    @Override
    public synchronized String receiveLine() throws IOException {
        if (broken.get()) {
            throw new IOException("MCP stdio 传输已失效(上次读取超时,通道可能已错乱): 需重建连接");
        }
        long timeout = dev.jclaudecode.net.Timeouts.stdioMillis();
        if (timeout <= 0) {
            String direct = reader.readLine();
            if (direct == null) {
                throw new IOException("MCP 服务端进程已退出(stdout 关闭)");
            }
            return direct;
        }
        // 读超时(notes/335):readLine 是阻塞调用且无法被 interrupt 唤醒,
        // 故放到虚拟线程里等,超时就放弃——卡死的子进程由 close() 的 destroy 收尾
        String[] box = new String[1];
        IOException[] failure = new IOException[1];
        Thread readerThread = Thread.ofVirtual().unstarted(() -> {
            try {
                box[0] = reader.readLine();
            } catch (IOException e) {
                failure[0] = e;
            }
        });
        readerThread.start();
        try {
            readerThread.join(timeout);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            // 审查 §8.2:中断与超时同属"调用方不再等待",必须与超时分支同纪律。
            // 旧写法只 interrupt()+抛 IOException,不置失效位也不关流 → 旧虚拟线程仍
            // 阻塞在 readLine 并持有 BufferedReader 内部锁,下一次 receiveLine 会起
            // 第二个读者,通道永久错乱。
            markBrokenAndClose();
            throw new IOException("等待 MCP 服务端响应时被中断", e);
        }
        if (readerThread.isAlive()) {
            // 标记失效 + 关流两件事收在 markBrokenAndClose();再抛超时让调用方知道
            // 这一轮没拿到响应。
            markBrokenAndClose();
            throw new IOException("等待 MCP 服务端响应超时(超过 " + timeout
                    + "ms 未收到一行;可用 JCC_MCP_STDIO_TIMEOUT_MS 调整;该连接已失效)");
        }
        if (failure[0] != null) {
            throw failure[0];
        }
        if (box[0] == null) {
            throw new IOException("MCP 服务端进程已退出(stdout 关闭)");
        }
        return box[0];
    }

    /**
     * 读失败(超时 / 被中断)的统一收尾:置失效位 + 关流,让阻塞中的读线程退出。
     *
     * <p>抽成一个方法而不是在两条出口各内联一份 —— "同一个事实两张表"最容易漏一处,
     * 审查 §8.2 的中断分支正是这么漏的。
     */
    private void markBrokenAndClose() {
        broken.set(true);
        // close() 里的 ProcessTree.killTree 用 taskkill.waitFor(5s)、process.waitFor(3s),
        // 两者都是可中断等待。若在中断标志置位时调用,会立刻抛 InterruptedException,
        // taskkill 来不及杀干净孙进程 → stdout 管道写端仍开着 → 阻塞中的 readLine 不退出。
        // 旧实现随后的 reader.close() 会去抢 BufferedReader 内部锁而永久挂起;第 18 批起
        // reader.close() 由 closeReaderBounded 有界兜底(至多 READER_CLOSE_TIMEOUT_MS)。
        // 仍临时消费中断位让杀树完整执行,收尾后原样恢复(上层仍需感知这次取消)。
        boolean interrupted = Thread.interrupted();
        try {
            close();
        } catch (IOException ignored) {
            // close 的异常不该盖掉"超时 / 被中断"这个真正的原因
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * 关闭 stdin 并终止子进程:先 {@code destroy},3 秒内未退出则 {@code destroyForcibly}。
     *
     * <p><b>有界返回(第 18 批 §1.1 8.4 / §3.3 决策②)</b>:末尾 {@code reader.close()} 通过
     * {@link #closeReaderBounded} 至多等 {@value #READER_CLOSE_TIMEOUT_MS}ms;Windows 上父进程
     * 先死、孙进程 reparent 仍持 stdout 管道写端时不再无限挂住 CLI 退出(超时放弃等待,
     * 由虚拟线程在孙进程退出后收尾)。
     *
     * <p>幂等:{@code writer.close()} 的异常被吞掉(管道早已断开是常态),
     * 对已结束的进程调 {@code destroy}/{@code waitFor} 也是无害的,reader.close 只发起一次,
     * 因此可重复调用。
     *
     * @throws IOException 关闭 reader 在时限内完成且失败;超时放弃等待不抛;子进程的终止失败不会抛出
     */
    @Override
    public void close() throws IOException {
        try {
            writer.close();
        } catch (IOException ignored) {
            // 已经断开则忽略
        }
        // R512(审查 §4.3):连同**孙进程**一起收。MCP stdio server 常以 `npx -y <pkg>`
        // 或 `node wrapper.js` 启动,真正的 server 是直接子进程的**子进程** —— 只杀直接
        // 子进程会留下孤儿 node 继续占端口/锁/内存,直到用户手动清理。
        // R523(审查挂账 3):平台口径改用 ProcessTree —— 此前这里只走 JVM 级
        // descendants(),而 BashTool R452 在 Windows 用 taskkill /T /F 内核级树杀。
        // descendants() 是快照,快照之后新 spawn 的孙进程会漏掉;taskkill /T 没有这个窗口。
        // 本处保留自己的 3 秒宽限期(MCP server 需要 flush 状态/关连接,与 Bash 超时的
        // "立刻死" 是不同语义),只统一"怎么杀"。
        dev.jclaudecode.ProcessTree.killTree(process);
        try {
            if (!process.waitFor(3, TimeUnit.SECONDS)) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
        }
        // 第 18 批(§1.1 8.4 / §3.3 决策②):reader.close() 必须有界。
        // 旧实现直接调用:Windows 上父进程先死、孙进程 reparent 后仍持 stdout 管道写端时,
        // 读线程卡在 ReadFile 持有 BufferedReader 内部锁,close() 抢锁无限等待,CLI 退不出
        // (批次 3A 实测 4508ms+;批次 18 用 OrphanGrandchildLauncher+ping 实测 >4s 仍存活)。
        // 决策②:书面接受 90% 捕获率 + close 有界超时兜底 —— 放到虚拟线程里关,至多等
        // READER_CLOSE_TIMEOUT_MS;超时返回 false(放弃等待,虚拟线程不阻止 JVM 退出)。
        if (readerCloseStarted.compareAndSet(false, true)) {
            closeReaderBounded(reader, READER_CLOSE_TIMEOUT_MS);
        }
    }

    /**
     * 有界关闭 {@code reader}:把 {@code reader.close()} 放到虚拟线程执行并至多等
     * {@code timeoutMs};超时返回 {@code false}(线程继续在后台等 BufferedReader 锁 / 管道收尾,
     * 虚拟线程不阻止 JVM 退出,不打断调用线程)。
     *
     * <p>包内可见供单元测试直接注入"close 阻塞"的假 reader,确定性验证有界语义,
     * 不依赖真实 Windows 管道拓扑。
     *
     * @param reader    待关 reader
     * @param timeoutMs 最长等待毫秒(<=0 视为不等:发起后立即放弃)
     * @return true = close 在时限内完成;false = 超时放弃等待(或等待被中断,中断位已恢复)
     * @throws IOException 在时限内完成且 close 抛出 IO 异常
     */
    static boolean closeReaderBounded(BufferedReader reader, long timeoutMs) throws IOException {
        java.util.concurrent.atomic.AtomicReference<IOException> failure =
                new java.util.concurrent.atomic.AtomicReference<>();
        Thread closer = Thread.ofVirtual().name("jcc-mcp-reader-close").start(() -> {
            try {
                reader.close();
            } catch (IOException e) {
                failure.set(e);
            }
        });
        try {
            if (timeoutMs > 0) {
                closer.join(timeoutMs);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        if (closer.isAlive()) {
            return false;
        }
        IOException err = failure.get();
        if (err != null) {
            throw err;
        }
        return true;
    }
}