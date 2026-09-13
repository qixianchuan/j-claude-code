package dev.jclaudecode.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;

/**
 * JSON-RPC 2.0 客户端(notes/15 §1):把 {@link Transport} 的"一行进一行出"
 * 提升成"请求—响应"语义,是 MCP 协议层与传输层之间唯一的适配点。
 *
 * <p>职责与取舍:
 * <ul>
 *   <li><b>id 关联</b>:每个请求分配一个单调递增的整数 id,响应靠 id 匹配。
 *       因为 {@link Transport} 是单条有序通道,实际一次只会有"一个请求在路上",
 *       所以 id 不匹配的情况按"忽略"处理即可,不需要做并发请求表。</li>
 *   <li><b>忽略一切非本请求的报文</b>:通知(无 id)和其它 id 的响应一律跳过继续读,
 *       这样服务端在响应前插发的通知/副作用请求不会打断本次调用。</li>
 *   <li><b>error 帧转异常</b>:JSON-RPC 的 {@code error} 是协议层的正常应答,
 *       但对调用方来说是失败,因此统一翻译成 {@link McpProtocolException}。</li>
 *   <li><b>坏帧容错</b>:解析失败的行、以及批处理数组(规范只要求"能接收",
 *       不要求解析)都当作坏帧跳过,而不是让整个会话崩掉。</li>
 * </ul>
 *
 * <p>协作方:由 {@code McpClient} 持有,驱动 {@code StdioTransport} /
 * {@code HttpTransport} 两种实现;对上暴露 {@link #call} 与 {@link #notify}。
 */
public final class JsonRpcClient {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final Transport transport;
    private int nextId;

    /**
     * 绑定一条传输通道。本对象不负责创建或关闭传输之外的生命周期。
     *
     * @param transport 底层通道,由调用方创建并在 {@link #close()} 中被关闭
     */
    public JsonRpcClient(Transport transport) {
        this.transport = transport;
    }

    /**
     * 发一个请求并阻塞等待它的响应。
     *
     * <p>前置条件:通道上当前没有"在路上"的请求——本方法是同步的,
     * 调用方不得在未返回前再发起一次调用。
     *
     * <p>会一直读到 id 匹配的响应为止:中间的坏帧、通知、其它 id 的响应都被跳过。
     * 因此服务端若永不响应,本方法会一直阻塞(超时由底层传输负责,
     * 如 {@code HttpTransport} 的 legacy 读超时)。
     *
     * <p><b>可并发调用</b>(审查 §2.7,round 489):本方法整体 {@code synchronized}
     * ——"发送 + 读到自己的响应"是一个不可分割的临界区。此前只把"不得并发"写进前置条件
     * 交给调用方,但调用方 {@code AgentLoop} 的并行只读批并不知道这条约束:
     * 一轮里出现两个 MCP prompt 工具时,两条请求会在一条通道上交错,
     * {@code HttpTransport} 的待发请求被后者覆盖(其注释自陈"前一条请求被静默丢弃"),
     * 先发者永远等不到自己的 id。加锁后并发退化为串行等待,结果仍然正确。
     *
     * @param method JSON-RPC 方法名,如 {@code tools/call}
     * @param params 参数对象;为 {@code null} 或 JSON null 时不写 params 字段
     * @return 响应里的 {@code result} 节点;若服务端未返回该字段则为 MissingNode
     * @throws IOException 传输层故障(含流已关闭),或底层读取超时
     * @throws McpProtocolException 响应里带 {@code error} 字段(协议层错误)
     */
    public synchronized JsonNode call(String method, JsonNode params) throws IOException {
        int id = ++nextId;
        ObjectNode request = MAPPER.createObjectNode();
        request.put("jsonrpc", "2.0");
        request.put("id", id);
        request.put("method", method);
        if (params != null && !params.isNull()) {
            request.set("params", params);
        }
        transport.send(request.toString());
        while (true) {
            String line = transport.receiveLine();
            // 传输返回 null 表示流已关闭;必须在这里显式转成 IOException,不能放任
            // 它流到 readTree(null):后者抛的是 IllegalArgumentException(未检查),
            // 既不会被上层的 catch (IOException) 捕获、穿透到调用栈顶层,
            // 又把"连接已断开"错误地描述成"报文格式有问题",排障方向会被带偏。
            if (line == null) {
                throw new IOException("MCP 传输返回空响应(流已关闭)");
            }
            JsonNode node;
            try {
                node = MAPPER.readTree(line);
            } catch (IOException e) {
                continue; // 坏帧/批处理数组:跳过
            }
            if (node == null || !node.has("id") || node.path("id").isNull()) {
                continue; // 通知(无 id)
            }
            if (node.path("id").asInt() != id) {
                continue; // 其它请求的响应(并发场景才可能出现;单线程即忽略)
            }
            if (node.has("error")) {
                JsonNode error = node.path("error");
                throw new McpProtocolException("JSON-RPC 错误 " + error.path("code").asInt()
                        + ": " + error.path("message").asText());
            }
            return node.path("result");
        }
    }

    /**
     * 发一个通知(无 id,按规范不需要回执)。
     *
     * <p>只保证"已交给传输层",不等待也不校验对端是否处理——
     * 通知失败(如 {@code notifications/initialized} 丢包)在协议上是可接受的。
     *
     * @param method JSON-RPC 方法名
     * @param params 参数对象;为 {@code null} 或 JSON null 时不写 params 字段
     * <p>与 {@link #call} 同一把锁:通知也要与请求互斥,否则通知的字节可能插进
     * 某个请求的"已发送、未读响应"窗口里,污染那条请求读到的帧。
     *
     * @throws IOException 传输层写入失败
     */
    public synchronized void notify(String method, JsonNode params) throws IOException {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("jsonrpc", "2.0");
        node.put("method", method);
        if (params != null && !params.isNull()) {
            node.set("params", params);
        }
        transport.send(node.toString());
    }

    /**
     * 关闭底层传输。幂等性取决于 {@link Transport#close()} 的实现约定。
     *
     * @throws IOException 关闭过程中的传输错误
     */
    public void close() throws IOException {
        transport.close();
    }
}