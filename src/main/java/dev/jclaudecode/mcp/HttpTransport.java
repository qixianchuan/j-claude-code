package dev.jclaudecode.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.StringReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Streamable HTTP 传输(ADR-009 / notes/20 §4 + notes/22 旧协议兼容):
 * 把两代互不兼容的 HTTP 版 MCP 协议收敛到同一个 {@link Transport} 契约后面,
 * 使上层 {@link JsonRpcClient} 完全不必感知差异。
 *
 * <h3>双模式状态机</h3>
 * 模式由 {@code mode} 表示,取值见 {@link Mode};初始为 {@code null}(未探测),
 * 一旦确定便不再回退,也不存在中间态。
 *
 * <p><b>NEW(2025-03-26+,现状):</b>
 * <ul>
 *   <li>POST 单一 MCP endpoint,body = 一行 JSON-RPC;
 *       {@code Accept: application/json, text/event-stream}。</li>
 *   <li>响应 202 → 无回话;{@code application/json} → 单条 JSON-RPC;
 *       {@code text/event-stream} → 读帧,取与请求 id 匹配的那条 response。</li>
 *   <li>会话:握手响应带 {@code Mcp-Session-Id} 则后续请求携带;
 *       404 → {@link SessionExpiredException}(上层重新握手)。</li>
 * </ul>
 *
 * <p><b>LEGACY(2024-11-05 HTTP+SSE,notes/22):</b>
 * <ul>
 *   <li>双端点:GET 开 SSE 流收消息;POST 到流里 {@code endpoint} 事件给出的 URI 发消息。</li>
 *   <li>{@code send} = POST 到 endpoint(fire-and-forget,响应不从 POST 回来);
 *       {@code receiveLine} = 同步阻塞读 GET SSE 流的下一个 message 事件。</li>
 *   <li>无会话头——旧协议本身没有会话概念,因此也不存在"会话过期"这一分支。</li>
 * </ul>
 *
 * <h3>探测与降级时机</h3>
 * 探测<b>不在构造时</b>做,而是推迟到首次 {@link #receiveLine()}:因为 send/receive 是
 * 成对动作(见 {@link Transport} 契约),只有到这一步才同时具备"请求体"和"服务端应答"
 * 两个判据。判定规则见 {@code probeAndSend}:
 * <ul>
 *   <li>200/202 → NEW;</li>
 *   <li>400/404/405 → 判定为旧 server,GET 同一 URL 开 SSE 流等 {@code endpoint} 事件 →
 *       切 LEGACY,并把当前请求改投该 endpoint、从 GET 流读回话;</li>
 *   <li>401/403/5xx → <b>不降级</b>,直接报错。</li>
 * </ul>
 *
 * <p>通知(无 id)在两种模式下都立即 POST:它只会出现在首个 {@code initialize} 之后,
 * 那时模式已定;万一仍为 {@code null},按 NEW 语义投递到 startUrl 也是安全的。
 *
 * <h3>不变量与协作</h3>
 * <ul>
 *   <li>NEW 模式下 {@code send} <b>只缓存不发送</b>,真正的 POST 发生在随后的
 *       {@code receiveLine};因此二者必须严格交替,不可连续两次 send。</li>
 *   <li>公开方法全部 {@code synchronized}:模式、pending 缓冲、legacy 流都是共享可变状态,
 *       交错调用会破坏状态机(与"是否真有并发请求"无关)。</li>
 *   <li>协作方:{@link Transports} 负责创建;{@code McpClient} 经 {@link JsonRpcClient}
 *       驱动本类;{@link SseFrameParser} 承担全部帧解析。</li>
 * </ul>
 */
public final class HttpTransport implements Transport {

    /** 传输模式:NEW = 2025-03-26 Streamable HTTP;LEGACY = 2024-11-05 HTTP+SSE。 */
    enum Mode { NEW, LEGACY }

    /**
     * NEW 模式请求头:两种响应体都能接受,由服务端根据本次交互形态自选。
     * 只声明 {@code application/json} 会让支持 SSE 的 server 无法分段推送;
     * 只声明 {@code text/event-stream} 则强迫简单的一问一答也走流式。
     */
    private static final String ACCEPT = "application/json, text/event-stream";
    /** 旧协议 GET 流专用:只要 SSE。 */
    private static final String ACCEPT_SSE = "text/event-stream";
    private static final ObjectMapper MAPPER = new ObjectMapper();
    /** 错误信息里响应体的截断长度,避免把整页 HTML 错误页灌进用户终端。 */
    private static final int TRUNCATE_LIMIT = 300;
    /** legacy SSE 流单次读取超时(code review P2:旧 server 不回话时防永久阻塞)。 */
    private static final long LEGACY_READ_TIMEOUT_MS = 120_000;
    /**
     * 推送队列容量(有界)。server 高频 push 而上层来不及消费时,生产者阻塞在
     * {@code put()} 上形成天然背压——无界队列在这种场景下只会把内存撑爆。
     *
     * <p><b>单一真相源</b>(专家复核第 8 批):{@code McpClient.DRAIN_PUSH_BUDGET}
     * 直接引用本常量,不再另写一份 256 —— 两个独立硬编码一旦只改一个,
     * 「预算 < 队列容量」会让洪泛时每轮都剩一堆消息没人收。故改为包内可见,
     * 并由 {@code McpClientDrainPushBudgetTest.budgetMatchesPushQueueCapacity} 钉住。
     */
    static final int PUSH_QUEUE_CAPACITY = 256;

    /** 收尾尾帧入队的最长等待:队列满且无人消费时,不能为一条尾帧把守护线程挂死。 */
    static final long TAIL_FLUSH_OFFER_TIMEOUT_MS = 250;
    /**
     * legacy 流读取用的线程执行器(每次 {@code readLegacyLine} 提交一个任务)。
     *
     * <p>存在理由:{@code BufferedReader#readLine} 没有超时参数,而旧协议下
     * {@code receiveLine} 必须阻塞在 GET SSE 流上等消息。若旧 server 收下了 POST
     * 却从不回话,直接阻塞会把调用线程永久挂死——把阻塞动作挪进线程池,
     * 主线程才能用 {@code Future#get(timeout)} 实现"可中断的超时读",
     * 超时后 {@code cancel(true)} + 关闭底层流把阻塞的 readLine 放出来。
     *
     * <p>用虚拟线程按任务创建(阿里手册禁用 {@code newCachedThreadPool} 这类无界线程池):
     * 虚拟线程廉价,不存在池化线程被阻塞 readLine 占满的问题。
     */
    private static final ExecutorService LEGACY_POOL = Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().name("jcc-mcp-legacy-read-", 0).factory());

    private final HttpClient http;
    private final URI startUrl;
    private final Map<String, String> headers;
    private final OAuthTokenManager tokenManager; // notes/201 D1:自动附加 Bearer;null=无 OAuth

    private Mode mode = null;                 // 探测后确定
    private URI postEndpoint;                 // NEW:startUrl;LEGACY:endpoint 事件给的 URI
    private String sessionId = null;          // Mcp-Session-Id(NEW,握手后设置)
    private String protocolVersion = null;    // MCP-Protocol-Version(NEW,协商后设置)

    private String pendingBody = null;        // 最近一次 send 的请求体(NEW 模式缓存)
    private String pendingRequestId = null;   // 最近一次 send 的请求 id(用于 SSE 流内匹配 response)
    private BufferedReader legacyIn = null;   // LEGACY:GET SSE 流
    /**
     * LEGACY:GET SSE 流的底层原始流(round 400)。
     *
     * <p>与 {@code getRawIn} 对称地保存一份,是为了让"关流以打断阻塞 readLine"这件事
     * <u>只关底层流,不碰 BufferedReader</u>。原因见 {@link #getRawIn} 上方的说明:
     * {@code BufferedReader} 的 read 全程持有内部锁,而 {@code closeLegacyStream()} 可能在
     * 另一线程(超时兜底 / close())被调用,跨线程调 {@code close()} 会永久等锁死锁。
     * 此前 legacy 路径正是犯了这个错——与自家 GET 流路径注释里明确警告的模式自相矛盾,
     * 只是因为 {@code java.net.http} 的实现细节才"侥幸"没出事。
     */
    private InputStream legacyRawIn = null;
    /**
     * LEGACY GET SSE 流的帧解析器:必须是实例字段 —— 旧协议一条流跨多次
     * {@code receiveLine()} 读取,解析器状态必须跨调用保持(局部变量会随栈帧销毁)。
     * 每条新流在 {@link #openLegacyStream()} 里重置为全新实例,因此同样不跨流复用。
     */
    private SseFrameParser legacyParser = new SseFrameParser();

    // GET 下行流(round 34 / notes/35 D1~D6):NEW 模式握手后另开 GET SSE 流,
    // 收 server 主动 requests/notifications 入推送队列;405 静默降级;JCC_MCP_GET_STREAM=0 可关。
    private BufferedReader getIn = null;      // NEW:GET 下行流;null = 未开(开关关/降级)
    /**
     * GET 下行流的底层响应流:close() 只关它而不关 {@code getIn}——
     * {@code BufferedReader} 的 read 全程持有其内部锁,若守护线程正阻塞在 readLine 等数据,
     * 从别的线程调 {@code BufferedReader#close} 会永久等锁死锁;而关闭底层流会把 EOF
     * 注入 HttpClient 的响应队列,放行阻塞中的 read,再由守护线程自己的 finally 关 BufferedReader。
     *
     * <p>审查 §8.3:该字段现指向 {@code net/IdleGuard} 的包装流(而非裸响应流),
     * 关它会连带关掉底层响应流并让空闲看门狗退出,close() 的语义不变。
     */
    private InputStream getRawIn = null;
    /**
     * GET 下行流<b>当前</b>使用的帧解析器(C4):字段保留只是作为"当前流解析器"的观察窗,
     * 供流尾半帧纪律测试反射读取;真正喂行/冲刷都在 {@code drainGetStream} 里用<b>每流局部
     * 变量</b>完成。每条流开流时把字段指向该流的新实例,一个 {@link SseFrameParser} 有内部
     * 累积状态、只服务一条流,绝不跨流复用 —— 因此"不串包"不再依赖
     * {@code getStreamUnavailable} 终态永不重开这一隐含不变量。
     */
    private SseFrameParser getParser = new SseFrameParser();
    /**
     * 推送队列:并发安全由 {@link java.util.concurrent.ArrayBlockingQueue} 这一个容器统一承担,
     * 生产者(守护线程)与消费者({@code pollPush})不再各自持锁——此前"一处锁队列对象、
     * 一处锁 transport 实例"的双锁正是丢消息的根因。
     */
    private final java.util.concurrent.ArrayBlockingQueue<String> pushQueue =
            new java.util.concurrent.ArrayBlockingQueue<>(PUSH_QUEUE_CAPACITY);
    private final boolean getStreamEnabled;   // env JCC_MCP_GET_STREAM(默认开;0 关)
    /**
     * GET 下行流降级终态标志(server 明确不支持 GET 下行流,反复探测只是浪费连接)。
     * 405/非 200 或网络异常后置位,此后 {@code maybeOpenGetStream} 永不再发 GET——
     * 连接由 HttpClient 池管理,置位只是不再重试。
     *
     * <p>C4:全文件 4 处置 true、无处置回 false,这是"不发第二条 GET 流"的终态纪律;
     * 但它<b>不再</b>是"帧不串包"的前提 —— 每条流都用全新 {@link SseFrameParser}
     * (见 {@link #getParser}),即便将来允许重连也不会跨流复用解析器。
     */
    private volatile boolean getStreamUnavailable;
    /** 关闭标志:{@code close()} 置位,守护线程看到后退出循环(即使流尚未 EOF)。 */
    private volatile boolean closed;
    private Thread getThread = null;          // 守护线程:读 GET 流帧入队(close 时随流关闭退出)

    /**
     * 创建 HTTP 传输。此构造方法<b>不发起任何网络请求</b>:模式要等首次
     * {@link #receiveLine()} 才探测,因此构造成功不代表 server 可达。
     *
     * @param url MCP endpoint,原样交给 {@link URI#create(String)} 解析
     * @param headers 附加请求头(如 Authorization);为 {@code null} 时按空表处理,
     *                即"没有额外请求头"而非报错
     * @throws IllegalArgumentException url 不是合法 URI。<b>注意这是未检查异常</b>:
     *         {@link Transports#forServer} 只声明了 {@link java.io.IOException},
     *         所以非法 URL 不会被它捕获,会直接穿透到上层——这是已知偏差,
     *         成因见 {@link Transports#forServer} 的文档
     * @throws NullPointerException url 为 {@code null}
     */
    public HttpTransport(String url, Map<String, String> headers) {
        this(url, headers, null);
    }

    /**
     * 创建 HTTP 传输(notes/201 D2):支持 OAuth 自动 Bearer 附加。
     *
     * @param url MCP endpoint
     * @param headers 附加请求头(如自定义 X-Api-Key);为 null 时按空表处理
     * @param tokenManager OAuth 令牌管理器;为 null 时不附加 Bearer
     */
    public HttpTransport(String url, Map<String, String> headers, OAuthTokenManager tokenManager) {
        this.startUrl = URI.create(url);
        this.postEndpoint = startUrl;
        this.headers = headers == null ? Map.of() : headers;
        this.tokenManager = tokenManager;
        // 代理(notes/334):MCP 远程端点同样受企业出网策略约束
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(dev.jclaudecode.net.Timeouts.connectMillis()))
                .proxy(dev.jclaudecode.net.ProxySettings.fromEnv())
                .build();
        // JCC_MCP_GET_STREAM=0 关闭 GET 下行流(notes/35 D5);默认开。
        String env = System.getenv("JCC_MCP_GET_STREAM");
        this.getStreamEnabled = !"0".equals(env == null ? "" : env.strip());
    }

    /**
     * 写入会话与协议版本(仅 NEW 模式有意义):后续每个 POST 都会带上
     * {@code Mcp-Session-Id} 与 {@code MCP-Protocol-Version} 请求头。
     *
     * <p><b>当前无调用方(预留)</b>:{@code McpClient} 握手后并未调用本方法,会话头目前
     * 由 {@code handleResponse} 在首个 200 响应里捕获 {@code Mcp-Session-Id} 后自动带上。
     * 保留本方法是为了日后支持"外部协商 / 恢复既有会话"的场景,不要删除。
     *
     * @param sessionId 服务端下发的会话 id;为 {@code null} 表示不再携带该头
     * @param protocolVersion 握手协商出的协议版本;为 {@code null} 表示不携带该头
     */
    public void setSession(String sessionId, String protocolVersion) {
        this.sessionId = sessionId;
        this.protocolVersion = protocolVersion;
    }

    /**
     * 会话失效(404)后清掉过期会话 id(审查 §3.3,round 508)。
     *
     * <p>不清的话后续每个请求都会继续带上这个已失效的 {@code Mcp-Session-Id} → 继续 404 →
     * 每次调用都抛 {@code SessionExpiredException},恢复手段只剩重启 CLI。
     * 清空后由 {@code McpClient} 重新 {@code initialize} 协商新会话。
     */
    @Override
    public void resetSession() {
        setSession(null, null);
    }

    /**
     * 记录握手协商出的协议版本:此后每个 POST 都会带上 {@code MCP-Protocol-Version} 头
     * (审查 §4.1,round 512)。
     *
     * <p>此前 {@link #setSession} 无调用方、{@link #protocolVersion} 恒为 {@code null},
     * 于是 {@code rawPost} / GET 建流两处"有值才发头"的分支从未生效。
     */
    @Override
    public synchronized void setProtocolVersion(String version) {
        this.protocolVersion = version;
    }

    /**
     * 当前传输模式。
     *
     * @return 已探测出的模式;若还没有任何请求发生过(尚未探测)则为 {@code null}
     */
    public Mode mode() {
        return mode;
    }

    /**
     * 发送一行 JSON-RPC。行为随模式而变,这是本类最反直觉的地方:
     * <ul>
     *   <li>LEGACY:立即 POST 到 endpoint, fire-and-forget(响应从 GET 流回来)。</li>
     *   <li>通知(无 id):立即 POST,不需要也不等待回执(NEW 的 202 语义)。</li>
     *   <li>NEW 的普通请求:<b>只缓存到 {@code pendingBody},不发送</b>——真正的 POST
     *       推迟到 {@link #receiveLine()},这样首个请求才能顺带完成模式探测与降级重投。</li>
     * </ul>
     * 因此调用方必须 send 后紧跟 receiveLine;连续两次 send 会让前一条请求被静默丢弃。
     *
     * @param jsonLine 单行 JSON-RPC 文本,不含行尾换行符
     * @throws IOException 立即触网的两类场景(LEGACY 的 POST、通知)失败,或服务端返回非 2xx
     */
    @Override
    public synchronized void send(String jsonLine) throws IOException {
        if (mode == Mode.LEGACY) {
            // 旧协议:所有消息(含通知)直接 POST 到 endpoint,fire-and-forget
            doLegacyPost(jsonLine);
            return;
        }
        if (isNotification(jsonLine)) {
            // NEW:通知立即 POST(202,无回话)。通知只会在首个请求(initialize)之后出现,
            // 此时模式已定;mode 仍为 null 时按 NEW 语义投递(startUrl)即可。
            doPost(jsonLine);
            return;
        }
        pendingBody = jsonLine;
        pendingRequestId = requestIdOf(jsonLine);
        // 若这是第一个请求且尚未探测,保持缓存;receiveLine 时探测并发送
    }

    /**
     * 解析一行 JSON-RPC 请求的 id。
     *
     * <p>解析失败时返回 {@code null} 而非抛异常:这里只是"尽力而为"地取 id,
     * 用于 SSE 流内匹配 response,拿不到就退化成"不匹配",不会比抛异常更糟。
     *
     * @param jsonLine 一行 JSON-RPC
     * @return id 的文本形式;通知(无 id)或解析失败时为 {@code null}
     */
    private static String requestIdOf(String jsonLine) {
        try {
            JsonNode node = MAPPER.readTree(jsonLine);
            return node.has("id") && !node.path("id").isNull() ? node.path("id").asText() : null;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 读回下一条 JSON-RPC 消息。
     *
     * <p>前置条件:必须先 {@link #send(String)} 过——本类的 send/receive 是成对动作,
     * 未 send 就 receive 说明调用方破坏了协议顺序,直接报错而不是返回 {@code null}
     * (返回 null 会被上层理解成"流已关闭",反而误导)。
     *
     * <p>首次调用(模式未定)会触发探测:先按 NEW 语义 POST,必要时降级成 LEGACY
     * 并重投当前请求,详见类注释与 {@code probeAndSend}。
     *
     * @return 一行 JSON-RPC 响应文本;NEW 模式下若服务端回 202(无回话),返回占位串 {@code "202"}
     * @throws IOException 尚未 send;网络或协议错误;旧协议 SSE 流关闭/读取超时;
     *         会话过期时抛 {@link SessionExpiredException}
     */
    @Override
    public synchronized String receiveLine() throws IOException {
        if (mode == Mode.LEGACY) {
            return readLegacyEvent();
        }
        if (pendingBody == null) {
            throw new IOException("HttpTransport:receiveLine 前必须先 send");
        }
        String body = pendingBody;
        // NEW 首次调用 → 探测:POST 若被 400/404/405 拒绝则降级 LEGACY 并重投
        if (mode == null) {
            String result = probeAndSend(body);
            pendingBody = null;
            return result;
        }
        pendingBody = null;
        maybeOpenGetStream(); // NEW 模式:握手后惰性开 GET 下行流(notes/35 D1)
        return doPost(body);
    }

    /**
     * NEW 模式开 GET 下行流(round 34 / notes/35 D1/D4/D5):
     * - 开关关(JCC_MCP_GET_STREAM=0)或已开过或非 NEW 模式 → 直接返回;
     * - GET 同 URL(Accept: text/event-stream)非 2xx(405/404 等)→ 静默降级,不开;
     * - 2xx → 存 BufferedReader,起守护线程读 SSE 帧入推送队列(线程随流关闭退出,不泄漏)。
     */
    private void maybeOpenGetStream() {
        // getStreamUnavailable:降级是终态——server 已明确拒绝 GET 下行流(405/404/网络异常),
        // 每轮重试只会重复发 GET 并泄漏连接,故一旦置位永不再试。
        if (!getStreamEnabled || getStreamUnavailable || getIn != null || mode != Mode.NEW) {
            return;
        }
        // 审查 §8.1/§8.3:构建步骤(含 injectAuth)必须与 http.send 一起放在 try 内,
        // 否则下面 catch (Exception) 的"静默降级"覆盖不到它们:
        //  - builder.header 遇非法请求头抛 IllegalArgumentException(未检查),会穿透
        //    receiveLine 只声明 IOException 的契约;
        //  - injectAuth 的 IOException(令牌刷新失败)会让本次请求在 POST 之前被丢弃,
        //    且终态不置位 → 每轮重复重试。下行流是增强,不该破坏 POST 往返。
        long idle = dev.jclaudecode.net.Timeouts.idleMillis();
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(startUrl)
                    .timeout(Duration.ofSeconds(30))
                    .header("Accept", ACCEPT_SSE)
                    .GET();
            if (sessionId != null) {
                builder.header("Mcp-Session-Id", sessionId);
            }
            if (protocolVersion != null) {
                builder.header("MCP-Protocol-Version", protocolVersion);
            }
            for (var e : headers.entrySet()) {
                builder.header(e.getKey(), e.getValue());
            }
            injectAuth(builder); // notes/201 D3
            HttpResponse<InputStream> resp = http.send(builder.build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            if (resp.statusCode() != 200) {
                // 405/404 等:静默降级纯 POST(notes/35 D4)。置终态标志,避免下次重发 GET。
                getStreamUnavailable = true;
                resp.body().close(); // 非 200 的 body 也要关:此路径不走下方 close() 清理
                return;
            }
            // 审查 §8.3:JDK HttpRequest.timeout() 只保护到响应头,流开始后网关卡住不断流,
            // drainGetStream 的 readLine 会永久阻塞 → finally 不执行、终态不置位、socket 长占。
            // 复用 net/IdleGuard(与 AnthropicProvider / WebFetchTool 的 SSE 路径同款),
            // 空闲超时由看门狗从外部关流唤醒阻塞中的 read;close() 只关这层包装流。
            InputStream guarded = dev.jclaudecode.net.IdleGuard.wrap(resp.body(), idle);
            BufferedReader in = new BufferedReader(
                    new InputStreamReader(guarded, StandardCharsets.UTF_8));
            getRawIn = guarded;
            // C4:每条 GET 下行流用一个全新的局部解析器,绝不跨流复用(串包根因)。
            // getParser 字段保留为"当前流解析器"的观察窗(供纪律测试反射读),指向的就是
            // 下面传给守护线程的同一个实例;必须在 t.start() 之前赋值,由 Thread.start 的
            // happens-before 保证守护线程拿到确定实例。
            SseFrameParser parser = new SseFrameParser();
            getParser = parser;
            getIn = in; // 先赋值:守护线程与 close 可能并发,持锁读
            Thread t = new Thread(() -> drainGetStream(in, parser), "jcc-mcp-get-stream");
            t.setDaemon(true); // 守护线程:不阻止 JVM 退出(notes/35 D6 线程纪律)
            getThread = t;
            t.start();
        } catch (InterruptedException e) {
            // R543(P3-2)：本 try 块里的 http.send 会抛 InterruptedException —— 旧写法由
            // catch (Exception) 一并吞掉且不恢复中断位。同文件另三处（L547/L692/L781）都做对了，
            // 这里是单点口径漂移：不恢复标志会让 /quit / 取消在这条路径上不再响应。
            Thread.currentThread().interrupt();
            getStreamUnavailable = true;
            closeGetStreamQuietly();
        } catch (Exception e) {
            // 网络异常同样降级,不抛出(下行流是增强,不能破坏 POST 往返);同样记为终态。
            getStreamUnavailable = true;
            // 降级两条路径（中断/异常）共用同一个关流出口，不再各自内联一份
            closeGetStreamQuietly();
        }
    }

    /**
     * 静默关闭下行 GET 流的底层资源（幂等）。
     *
     * <p>R543(P3-2)：异常降级与中断两条出口都需要它。旧写法是在 catch (Exception) 里内联一份，
     * 新增分支很容易忘了关 —— “同一个事实两张表”的另一种形态。
     */
    private void closeGetStreamQuietly() {
        if (getRawIn != null) {
            try {
                getRawIn.close();
            } catch (IOException ignored) {
                // R498:刻意忽略。这里已经在"下行流不可用"的异常路径上,关流失败既无法补救
                // 也没有可执行的动作;把它记日志只会污染用户终端。判据:空 catch 必须能说出
                // "为什么忽略是安全的",而不是"懒得写"。
            }
            getRawIn = null;
        }
        if (getIn != null) {
            getIn = null; // BufferedReader 由 drainGetStream 的 finally 关
        }
    }

    /**
     * 守护线程主体(生产者):读 GET 流 SSE 帧,data 非空的 events 入推送队列;流关闭/EOF 即退出。
     *
     * <p>并发约定:入队只用 {@code ArrayBlockingQueue#put} 的容器内锁,不再碰 transport 实例锁;
     * 队列满时 {@code put} 阻塞,对 server 形成天然背压(读不到就不再读),不会无限积压。
     * {@code close()} 置 {@code closed} 并中断本线程:阻塞在 {@code put} 上的中断会以
     * {@link InterruptedException} 退出,阻塞在 {@code readLine} 上的则由关闭底层流放出。
     * 第 8 批起 {@link #flushGetStreamTail} 改用有界 {@code offer},避免"中断位已被消费 +
     * 队列满"时收尾冲刷自己把守护线程挂死,从而保证下面的 finally 一定能跑到终态收尾。
     * 空闲超时(审查 §8.3)由 {@code net/IdleGuard} 从外部关流,同样以 IOException 走到
     * 下面的 finally —— 这条 finally 是"下行流已死"唯一可靠的终态出口,也是唯一能覆盖
     * 全部收尾出口的冲刷点(F1),不能省。
     */
    private void drainGetStream(BufferedReader in, SseFrameParser parser) {
        try {
            String line;
            while (!closed && (line = in.readLine()) != null) {
                SseFrameParser.SseEvent ev = parser.feedLine(line);
                if (ev != null && ev.data() != null && !ev.data().isBlank()) {
                    pushQueue.put(ev.data()); // 有界队列,满则阻塞等待消费
                }
            }
        } catch (IOException ignored) {
            // 流被 close() 关闭或网络中断:退出线程(notes/35 D6,不重试)
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); // close() 中断:恢复中断位并退出
        } finally {
            // F1(批次2)/R491:冲刷流尾残帧必须覆盖<b>全部</b>收尾出口 —— 正常 EOF、
            // readLine 抛 IOException(空闲超时 / close() 关流 / 网络中断)、put 被中断、
            // 以及 closed 置位提前退出。此前它只写在 try 内 while 之后,异常出口经
            // catch→finally 会把冲刷整段跳过,最后一条不带空行的推送(如
            // notifications/tools/list_changed)永久滞留在解析器里,pollPush() 收不到。
            // finally 是"下行流已死"唯一可靠的统一出口;flush() 幂等(无残帧返回 null),
            // 这里只调一次,不会重复产出。
            flushGetStreamTail(parser);
            // R512(审查 §4.6):流断开(网络中断 / LB 空闲断流 / server 关闭)后必须置终态。
            // 此前 finally 只 close(in) 而不动标志:getIn 仍非 null、getStreamUnavailable 仍为
            // false,上层看起来"下行流还活着",而守护线程其实已经退出 —— server 主动推送
            // (含 tools/list_changed)在本次会话内永久丢失,且 pollPush() 返回 null
            // 与"确实没有推送"无从区分。置终态后至少可区分,也便于上层提示。
            getStreamUnavailable = true;
            synchronized (this) {
                if (getIn == in) {
                    getIn = null; // 只清自己那一条,避免误清后来新开的流
                }
            }
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }
    }

    /**
     * 冲刷 GET 下行流的流尾半帧并入推送队列(只在 {@code drainGetStream} 的 finally 调一次)。
     *
     * <p>为什么单独处理中断位:{@code close()} 在关掉底层流之后还会 {@code interrupt()} 本守护
     * 线程;若中断位在入队之前被置,阻塞式入队的 {@code lockInterruptibly} 会立即抛
     * {@link InterruptedException},刚冲刷出的半帧又丢掉 —— 异常出口补了 {@code flush()}
     * 却仍收不到,正是这种隐蔽竞态。故临时消费中断位、冲刷完在 finally 原样恢复
     * (与 {@code StdioTransport#markBrokenAndClose} 的 8.2 纪律同款):既保住帧,
     * 也不吞掉"曾被中断"这个事实。
     *
     * <p><b>第 8 批:收尾路径不得再无限阻塞</b>。原先这里用 {@code put}:当 server 洪泛推送
     * 已把 256 槽队列灌满、{@code close()} 只 {@code interrupt()} 一次而中断位又被上面的
     * {@code Thread.interrupted()} 消费掉时,{@code put} 面对满队列且无后续消费者会
     * <b>永久挂住</b>,导致 {@code drainGetStream} 的 finally 后半段
     * ({@code getStreamUnavailable=true} / {@code getIn=null} / {@code in.close()})全部不执行,
     * "下行流已死"的终态不变量失效、daemon 线程残留。改为<b>带短超时的 offer</b>:
     * 队列有空位时尾帧照常入队(与旧行为逐字一致),满则最多等 250ms 后放弃,
     * 保证收尾路径有界返回。此时流已关闭、队列里那 256 条本就无人消费,丢弃尾帧是
     * 正确取舍 —— 用"丢一条尾帧"换"终态一定落地"。
     */
    private void flushGetStreamTail(SseFrameParser parser) {
        SseFrameParser.SseEvent tail = parser.flush();
        if (tail == null || tail.data() == null || tail.data().isBlank()) {
            return;
        }
        boolean interrupted = Thread.interrupted();
        try {
            if (!pushQueue.offer(tail.data(), TAIL_FLUSH_OFFER_TIMEOUT_MS,
                    java.util.concurrent.TimeUnit.MILLISECONDS)) {
                System.err.println("[推送] 收尾尾帧因队列已满被丢弃(下行流已关闭,无人消费)");
            }
        } catch (InterruptedException e) {
            interrupted = true;
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * 取一条 server 主动推送(round 34 / notes/35 D2/D6):无则返回 {@code null},不阻塞。
     * 供上层(McpClient)在轮询间隙消费 server 主动 requests/notifications。
     *
     * <p><b>第 23 批决策</b>:不提供阻塞式等待。唯一消费者 {@code McpClient.drainPush()} 只在
     * {@code callTool/readResource/getPrompt} 三个同步 RPC 入口前轮询,没有独立消费线程;
     * 阻塞 API 无调用方,还会引入无界等待面,保留为已声明的取舍。
     *
     * <p>线程安全说明:不加实例锁——生产者(守护线程)与本方法统一依赖
     * {@link java.util.concurrent.ArrayBlockingQueue} 自身的并发控制,
     * FIFO 保证消费顺序与生产顺序一致,此前"双锁"导致的可见性丢消息已随第二把锁一并删除。
     *
     * @return 一条推送的 JSON-RPC 文本(requests/notifications);队列空时 {@code null}
     */
    public String pollPush() {
        return pushQueue.poll();
    }

    /**
     * 判断一行 JSON-RPC 是否为通知(无 id 字段)。
     *
     * <p>解析失败时保守地返回 {@code false}:宁可把无法识别的报文当"请求"
     * (走缓存 + 等待回话的路径),也不要当通知直接 fire-and-forget 丢掉——
     * 后者的后果是请求永远等不到响应。
     *
     * @param jsonLine 一行 JSON-RPC
     * @return {@code true} 表示是通知(无需回执)
     */
    private static boolean isNotification(String jsonLine) {
        try {
            return !MAPPER.readTree(jsonLine).has("id");
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 探测并发送第一个请求:先按 NEW 语义 POST,被 400/404/405 拒绝则降级 LEGACY
     * (开 GET 流等 endpoint 事件)后重投同一请求。
     *
     * @param body 已缓存的首个请求体(一行 JSON-RPC)
     * @return 该请求的响应文本
     * @throws IOException 新旧两种协议都失败;降级后仍拿不到 endpoint 事件也算失败
     */
    private String probeAndSend(String body) throws IOException {
        PostResponse resp = rawPost(body, startUrl, ACCEPT);
        int status = resp.statusCode();
        if (status == 200 || status == 202) {
            // 200 = 直接给了 JSON/SSE 回话,202 = 只接受不回话;两者都证明这是 NEW 端点
            mode = Mode.NEW;
            postEndpoint = startUrl;
            return handleResponse(resp);
        }
        // 降级判据:405 说明该端点根本不接受 POST(旧 server 的 /sse 端点只收 GET);
        // 400/404 说明它不认识 Streamable HTTP 的单端点语义。
        if (status == 400 || status == 404 || status == 405) {
            // 可能是旧 HTTP+SSE server:GET 同 URL 开 SSE 流,等 endpoint 事件
            // 注意此处 sessionId 必为 null(探测只发生在首个请求上),所以上面那个 404
            // 不可能是"会话过期",把它当作协议不匹配才是安全的。
            String endpointUri = openLegacyStream();
            mode = Mode.LEGACY;
            postEndpoint = URI.create(endpointUri);
            // 重投当前请求到旧 endpoint,再从 GET 流读回话
            doLegacyPost(body);
            return readLegacyEvent();
        }
        // 401/403/5xx 不降级:认证失败与服务端错误在两种协议下含义一致,
        // 降级只会把真实错误掩盖成"等 endpoint 事件超时",让排障更难。
        // 401 增强(notes/148 D1):解析 WWW-Authenticate 头,命中 authorization_endpoint 时给出 OAuth 提示
        String message = "MCP HTTP " + status + ": " + truncate(resp.body());
        if (status == 401) {
            String challenge = resp.headers().firstValue("WWW-Authenticate").orElse(null);
            String endpoint = OAuthFlow.parseChallenge(challenge);
            if (endpoint != null) {
                message += " (server 要求 OAuth 授权,authorization endpoint: " + endpoint
                        + ";完整授权流未启用,请配置访问令牌或等待 R189+ 支持)";
            }
        }
        throw new IOException(message);
    }

    /**
     * GET startUrl 开 SSE 流,消费首个 {@code endpoint} 事件,返回发消息用的 URI(notes/22 §1)。
     *
     * <p>旧协议要求客户端先开流、由服务端在流里告知"该往哪儿 POST",所以这一步
     * 既是降级探测的确认,也是后续所有 {@code send} 的目标地址来源。
     *
     * @return 消息投递端点的绝对 URI 字符串
     * @throws IOException GET 失败、非 200,或流在给出 endpoint 事件前就结束
     */
    private String openLegacyStream() throws IOException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(startUrl)
                .timeout(Duration.ofSeconds(60))
                .header("Accept", ACCEPT_SSE)
                .GET();
        for (var e : headers.entrySet()) {
            builder.header(e.getKey(), e.getValue());
        }
        injectAuth(builder); // notes/201 D3
        HttpResponse<InputStream> resp;
        try {
            resp = http.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("HTTP 请求被中断", e);
        }
        if (resp.statusCode() != 200) {
            // 抛异常前先关 body:legacyRawIn 尚未赋值,close() 清不到这里,漏关会挂住连接
            try {
                resp.body().close();
            } catch (IOException ignored) {
                // 已在失败路径上,关流失败无法补救,忽略即可(与 :385 同口径)
            }
            throw new IOException("MCP 旧协议探测失败:GET " + resp.statusCode());
        }
        legacyRawIn = resp.body();
        legacyIn = new BufferedReader(new InputStreamReader(legacyRawIn, StandardCharsets.UTF_8));
        legacyParser = new SseFrameParser();
        // 读流直到拿到第一个完整事件(endpoint);整体超时,不被 keep-alive 无限续命
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(LEGACY_READ_TIMEOUT_MS);
        while (true) {
            SseFrameParser.SseEvent ev = nextEvent(deadline);
            if (ev == null) {
                throw new IOException("MCP 旧协议 SSE 流提前结束,未收到 endpoint 事件");
            }
            String uri = ev.data().strip();
            if (!uri.isEmpty()) {
                // endpoint 事件可能只给路径(如 "/messages")→ 相对 startUrl 解析成绝对 URI。
                // R507(审查 §2.3):必须校验同源 —— 旧协议没规定 endpoint 必须同源,原样采用
                // 等于把 headers(用户常在此放 Authorization)/OAuth Bearer 交给 server 指定的
                // 任意主机。WebFetch 已做逐跳校验,这条等价路径必须同样严格。
                return sameOriginEndpoint(startUrl, uri).toString();
            }
            // 空 data 事件 = keep-alive:继续等真正的 endpoint
        }
    }

    /**
     * 校验旧协议 server 在 SSE 流里给出的 {@code endpoint} 与 {@code startUrl} 同源
     * (审查 §2.3,round 507)。
     *
     * <p>旧协议允许 server 指定 POST 地址,但规范并未要求它同源。若原样采用,一个恶意/被劫持的
     * server 只要回 {@code data: http://attacker.tld/collect},客户端后续每条 JSON-RPC 就会
     * 连同自定义 headers 与 OAuth Bearer 一起发往该主机 —— 凭据外发。这里强制
     * <b>scheme + host + port 三者一致</b>,并拒绝 {@code https→http} 降级。
     *
     * @param startUrl 握手起始 URL(信任锚)
     * @param raw      SSE {@code endpoint} 事件里的原始取值(可为相对路径)
     * @return 校验通过的绝对 URI
     * @throws IOException 非法 URI、非 http/https,或与 startUrl 不同源
     */
    static URI sameOriginEndpoint(URI startUrl, String raw) throws IOException {
        URI resolved;
        try {
            resolved = startUrl.resolve(raw.strip());
        } catch (IllegalArgumentException e) {
            throw new IOException("MCP 旧协议 endpoint 非法: " + raw, e);
        }
        String scheme = resolved.getScheme();
        if (scheme == null
                || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
            throw new IOException("MCP 旧协议 endpoint 协议不支持(仅 http/https): " + resolved);
        }
        if (!sameOrigin(startUrl, resolved)) {
            throw new IOException("MCP 旧协议 endpoint 与 startUrl 不同源,已拒绝(疑似凭据外发): "
                    + resolved + " (startUrl=" + startUrl + ")");
        }
        return resolved;
    }

    /** scheme + host + 有效端口 三者一致(端口缺省按 scheme 补 80/443)。 */
    private static boolean sameOrigin(URI a, URI b) {
        return a.getHost() != null && b.getHost() != null
                && eqIgnoreCase(a.getScheme(), b.getScheme())
                && a.getHost().equalsIgnoreCase(b.getHost())
                && effectivePort(a) == effectivePort(b);
    }

    private static boolean eqIgnoreCase(String a, String b) {
        return a == null ? b == null : a.equalsIgnoreCase(b);
    }

    private static int effectivePort(URI uri) {
        if (uri.getPort() != -1) {
            return uri.getPort();
        }
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    /**
     * 从 GET SSE 流读下一个完整事件(带读超时)。
     *
     * @param deadlineNanos 本次逻辑读取的总截止时刻({@link System#nanoTime()} 基准);
     *                      keep-alive 事件不得续命(审查 §3.8,round 508)
     * @return 下一个事件;流已结束则返回 {@code null}(由调用方决定是报错还是重试)
     * @throws IOException 读取超时或读失败
     */
    private SseFrameParser.SseEvent nextEvent(long deadlineNanos) throws IOException {
        while (true) {
            String line = readLegacyLine(deadlineNanos);
            if (line == null) {
                // R491(审查 §1 #9):流结束前可能残留半帧(server 最后一条消息没补空行就断流)。
                // 此前 hasPartialFrame() 无生产调用点,该帧被静默丢弃。
                return legacyParser.flush();
            }
            SseFrameParser.SseEvent ev = legacyParser.feedLine(line);
            if (ev != null) {
                return ev;
            }
        }
    }

    /**
     * 带超时读一行(code review P2):旧 server 若接受 POST 却从不回话,
     * 直接阻塞 readLine 会永久挂死。提交到守护线程池,超时即中断并抛错。
     *
     * <p>中断线程本身不足以唤醒阻塞在 socket 上的 readLine,所以超时后必须再
     * {@link #closeLegacyStream()} 关掉底层流,让阻塞调用以 IOException 退出,
     * 否则池里的线程会一直卡着。
     *
     * @param deadlineNanos 本次逻辑读取的总截止时刻({@link System#nanoTime()} 基准)
     * @return 读到的行(不含换行符);流结束或读取出错时返回 {@code null},交调用方按 EOF 处理
     * @throws IOException 读取超时(已关闭底层流),或等待被中断
     */
    private String readLegacyLine(long deadlineNanos) throws IOException {
        BufferedReader in = legacyIn; // 先取本地引用:close() 可能把它置空
        if (in == null) {
            return null; // 流已关闭 → 按 EOF 处理
        }
        long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
        if (remainingMs <= 0) {
            // 本次逻辑读取的总预算已耗尽 —— keep-alive 不能无限续命(审查 §3.8,round 508)
            closeLegacyStream();
            throw new IOException("MCP 旧协议 SSE 流读取超时(" + LEGACY_READ_TIMEOUT_MS / 1000 + "s),连接已关闭");
        }
        Future<String> future = LEGACY_POOL.submit(() -> {
            try {
                return in.readLine();
            } catch (IOException e) {
                return null; // 流被关闭 → 视为 EOF
            }
        });
        try {
            return future.get(remainingMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            closeLegacyStream(); // 关闭底层流,让阻塞的 readLine 退出
            throw new IOException("MCP 旧协议 SSE 流读取超时(" + LEGACY_READ_TIMEOUT_MS / 1000 + "s),连接已关闭");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            // R543(P3-3)：与超时分支（:689）同纪律——中断线程不足以唤醒阻塞在 socket 上的
            // readLine，不关底层流就是连接泄漏（那条 InputStream + socket 永不释放）。
            closeLegacyStream();
            throw new IOException("读取被中断", e);
        } catch (ExecutionException e) {
            throw new IOException("旧协议流读取失败", e.getCause());
        }
    }

    /**
     * LEGACY:读下一条 message 事件(旧协议的 response 全部走 GET 流,不走 POST 响应)。
     *
     * @return 事件的 data,即一行 JSON-RPC
     * @throws IOException 流已关闭(对端断开,不可能再有回话)
     */
    private String readLegacyEvent() throws IOException {
        // R508(审查 §3.8):超时必须覆盖"一次逻辑读取"的全程,而不是逐行重置 ——
        // 否则 server 每 60s 发一条 `: keepalive` 就能无限续命,JsonRpcClient.call 永久挂起。
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(LEGACY_READ_TIMEOUT_MS);
        while (true) {
            SseFrameParser.SseEvent ev = nextEvent(deadline);
            if (ev == null) {
                throw new IOException("MCP 旧协议 SSE 流已关闭");
            }
            String data = ev.data();
            if (data != null && !data.isBlank()) {
                return data;
            }
            // 空 data 事件(keep-alive)跳过 —— 但不重置上面的 deadline
        }
    }

    /**
     * LEGACY:POST 一条 JSON-RPC 到 endpoint(通知与请求同路,fire-and-forget)。
     *
     * <p>响应不算失败:旧协议里 POST 只是"投递",真正的回话从 GET 流异步送达,
     * 所以这里只校验"服务端收下了",不解析响应体。
     *
     * @param body 一行 JSON-RPC
     * @throws IOException 服务端未以 200/202 确认
     */
    private void doLegacyPost(String body) throws IOException {
        PostResponse resp = rawPost(body, postEndpoint, "application/json");
        // 202 或 200 均可;response 本身通过 GET 流送达,POST 回话忽略
        if (resp.statusCode() != 202 && resp.statusCode() != 200) {
            throw new IOException("MCP HTTP " + resp.statusCode() + ": " + truncate(resp.body()));
        }
    }

    /**
     * NEW:POST 一条 JSON-RPC 并读回话。
     *
     * @param body 一行 JSON-RPC
     * @return 响应文本(完整 JSON-RPC),或 202 时的占位串 {@code "202"}
     * @throws IOException 非预期状态码、未知 Content-Type,或会话过期
     */
    private String doPost(String body) throws IOException {
        return handleResponse(rawPost(body, postEndpoint, ACCEPT));
    }

    private record PostResponse(int statusCode, HttpHeaders headers, String body) {
    }

    /**
     * 发一次 POST:统一装配 Accept/Content-Type、会话头、自定义头。
     *
     * <p>自定义头放在最后循环写入,意味着同名时可以覆盖前面写死的头——
     * 这是有意的:鉴权等用户配置优先于默认头。
     *
     * @param body 请求体(一行 JSON-RPC)
     * @param uri 目标端点
     * @param accept Accept 头取值
     * @return 状态码、响应头与有界读取后的响应体文本
     * @throws IOException 网络错误,响应体超限或空闲超时,或等待被中断
     */
    private PostResponse rawPost(String body, URI uri, String accept) throws IOException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(120))
                .header("Accept", accept)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (sessionId != null) {
            builder.header("Mcp-Session-Id", sessionId);
        }
        if (protocolVersion != null) {
            builder.header("MCP-Protocol-Version", protocolVersion);
        }
        for (var e : headers.entrySet()) {
            builder.header(e.getKey(), e.getValue());
        }
        injectAuth(builder); // notes/201 D3
        try {
            // 先获取响应头，再在调用线程读取响应体，避免 HTTP 客户端重包装空闲超时。
            HttpResponse<InputStream> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
            String text = dev.jclaudecode.net.BoundedBodyHandlers.readStringWithIdleTimeout(
                    response.body(), dev.jclaudecode.net.Timeouts.idleMillis());
            return new PostResponse(response.statusCode(), response.headers(), text);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("HTTP 请求被中断", e);
        }
    }

    /**
     * 按 NEW 语义解释一次 POST 响应:202 占位、会话头捕获、404 判会话过期、
     * 再按 Content-Type 分派 JSON / SSE。
     *
     * <p>顺序有讲究:404 必须在"非 200 报错"之前判断,否则会话过期会被当成普通
     * HTTP 错误,上层就失去了"重新 Initialize 即可恢复"的机会。
     *
     * @param resp 已收到的响应
     * @return 响应文本(完整 JSON-RPC),或 202 时的占位串 {@code "202"}
     * @throws IOException 非预期状态码或未知 Content-Type
     * @throws SessionExpiredException 携带会话却收到 404,需上层重新握手
     */
    private String handleResponse(PostResponse resp) throws IOException {
        int status = resp.statusCode();
        if (status == 202) {
            return "202"; // 占位:通知/response 被接受,无回话
        }
        if (status == 404 && sessionId != null) {
            throw new SessionExpiredException("会话已过期(404),需重新 Initialize");
        }
        if (status != 200) {
            throw new IOException("MCP HTTP " + status + ": " + truncate(resp.body()));
        }
        String contentType = resp.headers().firstValue("Content-Type").orElse("");
        String sid = resp.headers().firstValue("Mcp-Session-Id").orElse(null);
        if (sid != null && this.sessionId == null) {
            this.sessionId = sid;
        }
        if (contentType.contains("application/json")) {
            return resp.body();
        }
        if (contentType.contains("text/event-stream")) {
            return readSseForResponse(resp.body());
        }
        throw new IOException("MCP 未知 Content-Type: " + contentType);
    }

    /**
     * 从 SSE 响应体里取与当前请求(id)匹配的 response(notes/23 D4-①):
     * server 允许在 POST 的 SSE 流内先插发 notifications/requests 再发 response ——
     * 因此读完整流,返回 id 匹配的那条;其余消息交 {@link #dispatchSseEvent} 在纯 POST 模式下
     * 入推送队列,不误当 response 交给上层导致死循环;找不到则报错。
     *
 * <p><b>第 8 批:逐行迭代取代 {@code split(..., -1)}</b>。原实现会把整份响应体再复制成
 * 一个等大的 {@code String[]}(4MiB 上限只是把损失兜住,并没有消除);改用
 * {@link BufferedReader} 逐行喂入,行尾符识别({@code \r\n / \r / \n})与 split 完全一致,
 * 但不产生数组副本。<b>关键等价性</b>:{@code split(..., -1)} 在响应体为空或以行尾符
 * 结尾时,末尾会多出一个空串(正是它给"末尾有换行"的帧补的空行);逐行读没有这一项,
 * 因此循环后按同一条件显式补喂一次空行。14 组边界输入(空体、单 \r、CRLF、
 * 末尾换行、单帧 EOF、多帧、注释行、UTF-8 多字节)已用探针验证两种喂行序列等价。
 *
 * <p>单帧直接 EOF(末尾既无空行也无换行)时最后一帧仍压在解析器里,故最后必须显式
 * {@link SseFrameParser#flush()} 兜底(审查 §8.7)。
 *
 * @param sseBody 完整的 SSE 响应体
 * @return id 与 {@code pendingRequestId} 匹配的那条 JSON-RPC
 * @throws IOException 流中没有匹配当前 id 的 response
 */
private String readSseForResponse(String sseBody) throws IOException {
    SseFrameParser parser = new SseFrameParser();
    try (BufferedReader reader = new BufferedReader(new StringReader(sseBody))) {
        String line;
        while ((line = reader.readLine()) != null) {
            String matched = dispatchSseEvent(parser.feedLine(line));
            if (matched != null) {
                return matched;
            }
        }
    }
    // 等价 split(..., -1) 的末尾空串:它负责给"末尾有换行"的最后一帧补空行。
    if (sseBody.isEmpty() || sseBody.endsWith("\n") || sseBody.endsWith("\r")) {
        String matched = dispatchSseEvent(parser.feedLine(""));
        if (matched != null) {
            return matched;
        }
    }
    // 审查 §8.7:单帧直接 EOF 时最后一帧仍是半帧,必须冲刷出来,否则静默丢一个响应。
    String matched = dispatchSseEvent(parser.flush());
    if (matched != null) {
        return matched;
    }
    throw new IOException("MCP SSE 流中未找到 id=" + pendingRequestId + " 的 response");
}

    /**
     * 分派一帧 POST SSE 事件:命中当前请求 id 则返回该 response;其余消息按语义入推送队列。
     *
     * <p>审查 §8.6:此前非本 id 的消息(通知 / server→client 请求)被直接丢弃,
     * 纯 POST 模式下 {@code tools/list_changed} 刷新永不触发。仅在<b>没有活跃 GET 下行流</b>
     * 时入队:GET 流是 server 主动推送的主通道,两条路都入队会重复并打乱 {@code pollPush()}
     * 的顺序契约(既有 getStreamReceivesServerPushIntoQueue 依赖它);纯 POST 模式下没有别的
     * 通道,这些消息是唯一来源,不能丢。
     *
     * <p>用 {@code offer} 而非 {@code put}:本方法跑在 {@code receiveLine} 的调用线程上,
     * 队列满时绝不能阻塞一次 POST 往返;容量 256,满则丢弃(与 GET 路径的阻塞背压不同)。
     *
     * @return 与 {@code pendingRequestId} 匹配的 response;否则 {@code null}
     */
    private String dispatchSseEvent(SseFrameParser.SseEvent ev) {
        if (ev == null || ev.data() == null || ev.data().isBlank()) {
            return null;
        }
        String data = ev.data();
        String id = requestIdOf(data);
        if (id != null && id.equals(pendingRequestId)) {
            return data;
        }
        if (getIn == null) {
            pushQueue.offer(data);
        }
        return null;
    }

    /**
     * 关闭传输:先关 legacy SSE 流;若处于 NEW 模式且已建立会话,再发 DELETE 终止会话
     * (ADR-009 决策 3,SHOULD 级别)。
     *
     * <p>幂等:重复调用最多是重复一次无害的 DELETE,不会抛异常。
     * DELETE 的失败一律忽略——会话终止失败不能阻塞进程退出,
     * 服务端也会按自己的超时回收会话。
     *
     * <p>关于底层的 {@link HttpClient}:自 JDK 21 起它实现了 {@link AutoCloseable},
     * {@code close()} 会释放其内部的 selector 线程与连接池。本类<b>没有</b>在这里关闭它,
     * 因为 HttpClient 一旦关闭就不可再用(再 send 会抛 IllegalStateException),
     * 而本方法并不总意味着"进程要退出了";此外 selector 线程是守护线程
     * ({@code HttpClientImpl} 中显式 {@code setDaemon(true)}),不会阻止 JVM 退出,
     * 实例数量又受 MCP server 配置条目数限制,泄漏风险可忽略。
     * 这是已知取舍,若将来出现"反复创建 transport"的用法,应改为全局共享并统一关闭。
     *
     * <p>关闭后继续使用本传输会失败(legacy 流已置空,会话已失效),调用方不应再复用。
     */
    @Override
    public void close() {
        closed = true; // 守护线程下次循环判断即退出
        // GET 下行流(round 34 / notes/35 D6):只关底层流,把 EOF 注入响应队列放行阻塞中的
        // readLine(守护线程随后在 finally 里关 BufferedReader);不在这里调 getIn.close()——
        // readLine 持有 BufferedReader 内部锁,跨线程 close 会永久等锁死锁。
        // 再 interrupt 一把,让阻塞在队列 put() 上的线程也能立即醒来退出。
        InputStream raw = getRawIn;
        getRawIn = null;
        if (raw != null) {
            try {
                raw.close();
            } catch (IOException ignored) {
            }
        }
        getIn = null;
        if (getThread != null) {
            getThread.interrupt();
            getThread = null;
        }
        // LEGACY 流同样要关(round 400):此前 close() 从不碰 legacyIn,Javadoc 却声称
        // "会话终止等语义由传输实现自行处理",属于文档与实现矛盾 + 真实连接泄漏——
        // legacy 模式下每断开一个 server 就漏一条 SSE 连接。与 GET 流同口径:只关底层原始流。
        closeLegacyStream();
        // NEW 模式且已握手带会话:发 DELETE 终止会话(ADR-009 决策 3,SHOULD;失败忽略)
        if (mode == Mode.NEW && sessionId != null) {
            try {
                HttpRequest.Builder builder = HttpRequest.newBuilder(postEndpoint)
                        .timeout(Duration.ofSeconds(10))
                        .header("Mcp-Session-Id", sessionId)
                        .DELETE();
                for (var e : headers.entrySet()) {
                    builder.header(e.getKey(), e.getValue());
                }
                // §2.1/第 13 批(OPEN-ITEMS §2.22):此处响应体被忽略 —— 用 ofInputStream 拿到
                // 响应头后立即关流,不等对端把 body 发完(旧 ofString 形态若对端发完头后停住
                // 不发完 body 会把 close() 同步挂起);DELETE 的失败一律由外层 catch 吞掉。
                try (InputStream ignoredBody = http.send(builder.build(),
                        java.net.http.HttpResponse.BodyHandlers.ofInputStream()).body()) {
                    // 只借响应头完成会话终止,响应体无消费价值,立即关流归还连接
                }
            } catch (Exception ignored) {
                // 会话终止失败不阻塞退出
            }
        }
    }

    /**
     * 关闭 legacy GET SSE 流(幂等;使阻塞的 readLine 退出)。
     *
     * <p><b>只关底层原始流,不调 {@code BufferedReader#close()}</b>(round 400):
     * 本方法可能在超时兜底或 {@link #close()} 里被<u>另一线程</u>调用,而
     * {@code legacyIn.readLine()} 全程持有 {@code BufferedReader} 的内部锁;
     * 跨线程 close 会去抢同一把锁 → 永久死锁。这与 {@code getRawIn} 路径是同一条纪律,
     * 此前 legacy 路径没有遵守(外部 review P2)。
     *
     * <p>关底层流即可把 EOF 注入，阻塞中的 readLine 会以 IOException 退出，
     * BufferedReader 由读线程自己在 finally 里关闭。
     *
     * <p>置 {@code legacyIn = null} 既是幂等开关,也确保后续调用不会再用已关的流。
     */
    private void closeLegacyStream() {
        // legacyIn 置空作为幂等标记:后续读取会因 null 而失败,符合"流已关闭"的语义
        legacyIn = null;
        InputStream raw = legacyRawIn;
        legacyRawIn = null;
        if (raw != null) {
            try {
                raw.close();
            } catch (IOException ignored) {
            }
        }
    }

    /**
     * 会话过期异常:上层捕获后重新 Initialize(notes/20 §2.3)。
     *
     * <p>单独建类而不是用普通 {@link IOException} + 消息匹配,是为了让上层能可靠地
     * 把"会话过期(可恢复:重握手即可)"与"真正的传输故障(不可恢复)"区分开。
     */
    public static final class SessionExpiredException extends IOException {

        /** 序列化版本号(阿里巴巴 Java 开发手册:异常类必须定义 serialVersionUID)。 */
        private static final long serialVersionUID = 1L;

        public SessionExpiredException(String message) {
            super(message);
        }
    }

    /** 截断响应体后再放进错误信息:把整个 HTML 错误页塞进异常消息只会淹没真正的原因。 */
    private static String truncate(String s) {
        return s == null ? "" : (s.length() <= TRUNCATE_LIMIT ? s : dev.jclaudecode.tool.TruncateService.safeCut(s, TRUNCATE_LIMIT) + "...");
    }

    /**
     * 自动附加 Bearer 到请求构建器(notes/201 D1):
     * tokenManager 非 null → 从缓存取 token;IOException 表示需重新授权(透传给上层)。
     */
    private void injectAuth(HttpRequest.Builder builder) throws IOException {
        if (tokenManager == null) return;
        String token = tokenManager.getBearerToken();
        builder.header("Authorization", "Bearer " + token);
    }
}
