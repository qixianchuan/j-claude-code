package dev.jclaudecode.mcp;

import java.io.IOException;

/**
 * MCP 传输层契约(ADR-006 §2):把"协议消息"与"承载它的通道"解耦。
 *
 * <p>上层 {@link JsonRpcClient} 只认"一行一条 JSON-RPC",不关心这行来自子进程 stdout、
 * HTTP 响应体还是测试里的内存队列;新增一种接入方式只需实现本接口,协议层零改动。
 *
 * <p><b>核心不变量:send 与 receiveLine 严格交替。</b>{@link JsonRpcClient#call} 的语义是
 * "发一个请求,然后读回它的响应",所以这两个方法不是两条独立的自由读写流,而是一对
 * 成对的动作。{@link HttpTransport} 把这一点发挥到了极致:{@code send} 只把请求体缓存下来,
 * 真正的网络发送发生在随后的 {@code receiveLine} 里——因为首个请求还要承担协议模式探测。
 *
 * <p><b>实现者约定:</b>
 * <ul>
 *   <li>线程安全不是强制要求,但现有实现都给 {@code send}/{@code receiveLine} 加了
 *       {@code synchronized};理由不是"可能有并发请求",而是这些实现内部持有模式、
 *       pending 缓冲等共享可变状态,交错调用会破坏状态机。新增实现若同样有状态,应照此办理。</li>
 *   <li>{@link #receiveLine()} 返回 {@code null} 是合法的,含义是"对端关闭了流";
 *       调用方必须自行把它翻译成有意义的 {@link IOException},否则会把"连接已断"
 *       误判成"收到一条坏消息"。</li>
 *   <li>{@link #close()} 必须幂等:它既在正常退出时被调用,也在握手失败时作为
 *       补偿被调用(见 {@code McpClient#connect}),重复/嵌套调用都不得抛异常。</li>
 * </ul>
 *
 * <p>协作方:{@code StdioTransport}(子进程 stdio)、{@code HttpTransport}(Streamable HTTP /
 * 旧 HTTP+SSE),由 {@link Transports} 按配置择一创建。
 *
 * @see JsonRpcClient
 * @see Transports
 */
public interface Transport {

    /**
     * 发送一行 JSON-RPC 消息。
     *
     * <p>实现负责补行尾换行符,入参 {@code jsonLine} 本身不含换行。
     * 本方法返回只代表消息已交给通道,不保证对端已处理;对请求的响应要通过随后的
     * {@link #receiveLine()} 读取。
     *
     * @param jsonLine 单行 JSON-RPC 文本,不含行尾换行符;不得为 {@code null}
     * @throws IOException 写入失败,或底层连接已断开/子进程已退出
     */
    void send(String jsonLine) throws IOException;

    /**
     * 读取下一条消息(一行 JSON-RPC)。
     *
     * <p><b>返回 {@code null} 的语义是"流已关闭(EOF)"</b>,不是"暂时没有数据":
     * 本接口是阻塞语义,不存在"无数据可读"这一状态。调用方收到 {@code null} 后
     * 不应再重试,而应视作连接终止。
     *
     * <p>实现也可以选择不返回 {@code null}、直接抛 {@link IOException}
     * ({@code StdioTransport} 正是如此,它把 stdout 关闭翻译成"服务端进程已退出")。
     * 两种写法对调用方等价,因此调用方必须同时处理二者。
     *
     * @return 一行 JSON-RPC 文本(不含行尾换行符);流已关闭则返回 {@code null}
     * @throws IOException 读取失败;实现亦可选择把"流已关闭"直接表达为异常
     */
    String receiveLine() throws IOException;

    /**
     * 释放底层资源(子进程、HTTP 连接、SSE 流等)。
     *
     * <p>必须幂等:关闭后重复调用应静默返回,不得因"已关闭"而报错。
     * 关闭后继续调用 {@link #send} 或 {@link #receiveLine} 的行为未定义
     * (通常抛 {@link IOException}),调用方不应依赖任何特定结果。
     *
     * @throws IOException 关闭过程中出错;实现应尽量吞掉可忽略的错误以保证幂等
     */
    void close() throws IOException;

    /**
     * 从推送队列取一条 server 主动推送(notes/42 D1):notifications/requests。
     * 默认实现返回 null(StdioTransport 无下行流);HttpTransport 重写为真实队列消费。
     *
     * @return JSON-RPC 文本;队列空或传输不支持推送时返回 null
     */
    default String pollPush() {
        return null;
    }

    /**
     * 会话失效后的重置钩子(审查 §3.3,round 508)。
     *
     * <p>NEW 模式收到 404(会话过期)时由 {@code McpClient} 调用:清掉过期的会话 id,
     * 使随后的 {@code initialize} 能重新协商一个新会话。默认无操作 —— stdio 等传输
     * 没有"会话"概念,不受影响。
     */
    default void resetSession() {
        // 无会话概念的传输无需处理
    }

    /**
     * 告知传输层握手协商出的协议版本(审查 §4.1,round 512)。
     *
     * <p>Streamable HTTP 规范要求 {@code initialize} 之后每个请求都带
     * {@code MCP-Protocol-Version}。此前协商结果被丢弃、字段恒为 {@code null},
     * 发请求头的两处代码从未生效(等于死代码)。默认无操作 —— stdio 等传输不涉及该头。
     *
     * @param version 服务端应答里的协议版本;为 {@code null} 表示不携带该头
     */
    default void setProtocolVersion(String version) {
        // 默认:不带协议版本头的传输无需处理
    }
}