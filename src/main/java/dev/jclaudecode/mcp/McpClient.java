package dev.jclaudecode.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * MCP 客户端(notes/15 §2/§6 + notes/21 §3):面向一个 MCP server 的门面。
 *
 * <p>职责:建立连接并完成握手({@code initialize} → {@code notifications/initialized} →
 * {@code tools/list}),提供工具调用({@code tools/call}),并消费 resources / prompts
 * (FR-54,ADR-010)。
 *
 * <p>设计取舍:
 * <ul>
 *   <li><b>握手即连接</b>:{@link #connect} 返回的对象已经完成能力协商与工具发现,
 *       因此不存在"连上了但没准备好"的中间状态,调用方拿到就能用;
 *       代价是连接成本集中在一次调用里,失败也一次性暴露。</li>
 *   <li><b>能力驱动</b>:只有 server 在握手时声明了 {@code resources}/{@code prompts}
 *       能力,才去拉对应清单并注册包装工具(ADR-010);不声明就不打扰,
 *       避免对不支持的 server 发出注定失败的请求。</li>
 *   <li><b>失败给可读错误而不崩</b>:整体设计成"单个 MCP server 不可用不影响主流程",
 *       所以异常都携带中文可读信息,由上层决定是警告跳过还是上报。</li>
 *   <li><b>只消费文本</b>:二进制 / 多媒体内容块统一跳过并计数标注(ADR-010 §4),
 *       因为本项目的工具结果最终要拼进 LLM 提示词,塞二进制没有意义。</li>
 * </ul>
 *
 * <p>协作方:由配置加载({@link McpConfig})与传输工厂({@link Transports})支撑,
 * 内部持有 {@link JsonRpcClient};三个适配器 {@code McpTool} / {@code McpResourceTool} /
 * {@code McpPromptTool} 消费本类暴露的清单,把 MCP 能力包装成普通 Tool。
 *
 * <p>协议版本默认 {@value #PROTOCOL_VERSION},但实际以服务端应答为准(允许降级)。
 */
public final class McpClient implements AutoCloseable {

    public static final String PROTOCOL_VERSION = "2025-03-26";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * 单次 {@link #drainPush()} 的消费预算(第 8 批)。
     *
     * <p><b>直接取 {@link HttpTransport#PUSH_QUEUE_CAPACITY}</b>(专家复核第 8 批):
     * 原先两边各写一个 256,改了队列容量却忘记改预算就会出现「预算 < 容量」——
     * 洪泛时每次 RPC 都消费不完一整轮积压。保持同一个常量,并由
     * {@code McpClientDrainPushBudgetTest.budgetMatchesPushQueueCapacity} 钉住。
     * 正常场景待消费推送数远小于容量,语义仍是"一次清空";超出的留给下一次入口。
     */
    private static final int DRAIN_PUSH_BUDGET = HttpTransport.PUSH_QUEUE_CAPACITY;

    /** 服务端暴露的一个工具(名称/描述/参数 JSON Schema)。 */
    public record ToolSpec(String name, String description, JsonNode inputSchema) {
    }

    /** 服务端暴露的一个资源(uri/名称/描述/MIME)。 */
    public record ResourceSpec(String uri, String name, String description, String mimeType) {
    }

    /** 资源模板(参数化 URI,RFC6570)。 */
    public record ResourceTemplateSpec(String uriTemplate, String name, String description) {
    }

    /** 服务端暴露的一个提示词模板。 */
    public record PromptSpec(String name, String description) {
    }

    private final JsonRpcClient rpc;
    private final Transport transport; // round 41/notes/42:轮询推送队列(notes/42 D1)
    private final String serverName;
    /** R469:tools/list_changed 通知后可重拉刷新(此前握手时一次性固化)。 */
    private volatile List<ToolSpec> tools;
    /** R470:close 置位;死连接判断依据。 */
    private volatile boolean closed;
    private final List<ResourceSpec> resources;
    private final List<ResourceTemplateSpec> resourceTemplates;
    private final List<PromptSpec> prompts;
    private final boolean hasResources;
    private final boolean hasPrompts;

    // R514:/mcp 面板可观测性。lastError 在成功调用时清空(面板显示"正常"),
    // 失败时记录"方法: 原因"(截断 200 字符);lastLatencyMs 为最近一次成功 RPC 的耗时,
    // -1 = 尚未调用过。仅用于展示,不参与任何重试/裁决逻辑。
    private volatile String lastError;
    private volatile long lastLatencyMs = -1;

    private McpClient(JsonRpcClient rpc, Transport transport, String serverName, List<ToolSpec> tools,
                      List<ResourceSpec> resources, List<ResourceTemplateSpec> resourceTemplates,
                      List<PromptSpec> prompts, boolean hasResources, boolean hasPrompts) {
        this.rpc = rpc;
        this.transport = transport;
        this.serverName = serverName;
        this.tools = tools;
        this.resources = resources;
        this.resourceTemplates = resourceTemplates;
        this.prompts = prompts;
        this.hasResources = hasResources;
        this.hasPrompts = hasPrompts;
    }

    /**
     * 在给定传输上完成握手并返回可用客户端。
     *
     * <p><b>失败即关闭传输</b>:握手一旦失败就立刻 {@code transport.close()},
     * 否则会泄漏资源——stdio 场景残留一个永不退出的子进程,
     * HTTP 场景残留一个服务端会话(审查 round 28 修复)。
     * 关闭本身的异常会被附加为 suppressed,不掩盖原始失败原因。
     *
     * @param transport 已建立的传输通道;无论成败,其所有权都转移给本方法
     * @param serverName 配置里的 server 名字,用于拼工具名与错误信息
     * @return 已完成握手的客户端
     * @throws IOException 握手失败(传输故障或协议层错误);传输已随之关闭
     */
    public static McpClient connect(Transport transport, String serverName) throws IOException {
        JsonRpcClient rpc = new JsonRpcClient(transport);
        try {
            return handshake(rpc, transport, serverName);
        } catch (IOException | RuntimeException e) {
            // 握手失败必须关闭传输:stdio 场景会残留一个永不退出的子进程,
            // HTTP 场景会残留服务端会话(审查 round 28 修复)。
            try {
                transport.close();
            } catch (Exception suppressed) {
                e.addSuppressed(suppressed);
            }
            throw e;
        }
    }

    /** initialize 请求参数(握手与重握手共用,审查 §3.3,round 508)。 */
    private static ObjectNode initParams() {
        ObjectNode params = JsonNodeFactory.instance.objectNode();
        params.put("protocolVersion", PROTOCOL_VERSION);
        ObjectNode capabilities = params.putObject("capabilities");
        capabilities.putObject("tools");
        ObjectNode clientInfo = params.putObject("clientInfo");
        clientInfo.put("name", "jcc");
        clientInfo.put("version", "0.4");
        return params;
    }

    /**
     * 握手:initialize → 版本协商 → initialized 通知 → 按能力拉清单。
     *
     * <p>顺序不可调换:{@code notifications/initialized} 必须在 initialize 之后
     * (否则 server 尚未就绪),而 {@code tools/list} 等必须在该通知之后
     * (否则 server 可以合法地拒绝服务)。
     *
     * @param rpc 已绑定传输的 JSON-RPC 客户端
     * @param serverName server 名字,仅用于最终构造
     * @return 装配好的客户端
     * @throws IOException 任一步失败;{@code resources/templates/list} 除外(非必须,忽略)
     */
    private static McpClient handshake(JsonRpcClient rpc, Transport transport, String serverName) throws IOException {
        JsonNode initResult = rpc.call("initialize", initParams());
        // 版本协商:以服务端应答为准(我们用到的原语跨版本稳定,所以允许它降级;
        // 这里只记录结果,不做强校验——强校验会让 server 的轻微版本差异变成连不上)
        String negotiated = initResult.path("protocolVersion").asText(PROTOCOL_VERSION);
        // R512(审查 §4.1):协商结果此前赋完就丢 —— 传输层的 protocolVersion 恒为 null,
        // MCP-Protocol-Version 头从未发出(规范要求在 initialize 之后每个请求都携带)。
        transport.setProtocolVersion(negotiated);
        rpc.notify("notifications/initialized", null);

        // server 能力:是否声明 resources / prompts(ADR-010:声明才注册包装工具)
        JsonNode serverCaps = initResult.path("capabilities");
        boolean hasResources = serverCaps.has("resources");
        boolean hasPrompts = serverCaps.has("prompts");

        List<ToolSpec> tools = new ArrayList<>();
        JsonNode listResult = rpc.call("tools/list", null);
        for (JsonNode tool : listResult.path("tools")) {
            tools.add(new ToolSpec(
                    tool.path("name").asText(),
                    tool.path("description").asText(""),
                    tool.path("inputSchema")));
        }

        List<ResourceSpec> resources = new ArrayList<>();
        List<ResourceTemplateSpec> templates = new ArrayList<>();
        if (hasResources) {
            JsonNode res = rpc.call("resources/list", null);
            for (JsonNode r : res.path("resources")) {
                resources.add(new ResourceSpec(
                        r.path("uri").asText(),
                        r.path("name").asText(""),
                        r.path("description").asText(""),
                        r.path("mimeType").asText("")));
            }
            try {
                JsonNode tpl = rpc.call("resources/templates/list", null);
                for (JsonNode t : tpl.path("resourceTemplates")) {
                    templates.add(new ResourceTemplateSpec(
                            t.path("uriTemplate").asText(),
                            t.path("name").asText(""),
                            t.path("description").asText("")));
                }
            } catch (McpProtocolException e) {
                // 模板列表非必须:server 未实现时忽略,不崩(容错)
                templates = List.of();
            }
        }

        List<PromptSpec> prompts = new ArrayList<>();
        if (hasPrompts) {
            JsonNode pr = rpc.call("prompts/list", null);
            for (JsonNode p : pr.path("prompts")) {
                prompts.add(new PromptSpec(p.path("name").asText(), p.path("description").asText("")));
            }
        }

        return new McpClient(rpc, transport, serverName, tools, resources, templates, prompts, hasResources, hasPrompts);
    }

    /**
     * 配置里的 server 名字。
     *
     * @return server 名,同时是各包装工具名的前缀
     */
    public String serverName() {
        return serverName;
    }

    /**
     * 服务端暴露的工具列表(不可变)。
     *
     * @return 握手时拉取到的工具;server 无工具时为空列表
     */
    public List<ToolSpec> tools() {
        return Collections.unmodifiableList(tools);
    }

    /** 服务端暴露的资源列表(不可变;server 未声明 resources 时为空)。 */
    public List<ResourceSpec> resources() {
        return Collections.unmodifiableList(resources);
    }

    /**
     * 服务端暴露的资源模板(不可变;server 未声明 resources 或不支持模板时为空)。
     *
     * @return 资源模板列表,uri 为 RFC 6570 模板
     */
    public List<ResourceTemplateSpec> resourceTemplates() {
        return Collections.unmodifiableList(resourceTemplates);
    }

    /** 服务端暴露的提示词列表(不可变;server 未声明 prompts 时为空)。 */
    public List<PromptSpec> prompts() {
        return Collections.unmodifiableList(prompts);
    }

    /**
     * 服务端是否在握手中声明了 resources 能力。
     *
     * @return {@code true} 表示可以安全调用 {@link #readResource(String)}
     */
    public boolean hasResources() {
        return hasResources;
    }

    /**
     * 服务端是否在握手中声明了 prompts 能力。
     *
     * @return {@code true} 表示可以安全调用 {@link #getPrompt(String, JsonNode)}
     */
    public boolean hasPrompts() {
        return hasPrompts;
    }

    /**
     * 轮询推送队列(notes/42 D1):从 transport.pollPush() 消费 server 主动推送,
     * notification→日志;request→警告(未来支持响应)。非阻塞,队列空即返回。
     *
     * <p><b>第 8 批:单次消费加 {@value #DRAIN_PUSH_BUDGET} 条预算</b>。GET 守护线程用
     * 有界队列 {@code put} 持续填充,若 server 推送快于消费,{@code pollPush()} 会一直
     * 非 null —— 无上界的 while 会把 {@code callTool / readResource / getPrompt}
     * 三个同步 RPC 入口永久卡在推送消费里,工具调用永不返回。加预算后,
     * 单次 RPC 入口最多消费一个队列容量的量,剩余推送由下一次入口继续处理;
     * 不改 notes/42 D1 的"call() 前轮询"模型,也不把非阻塞语义改成阻塞等待。
     */
    void drainPush() {
        if (transport == null) return;
        int budget = DRAIN_PUSH_BUDGET;
        String data;
        while (budget-- > 0 && (data = transport.pollPush()) != null) {
            try {
                JsonNode node = MAPPER.readTree(data);
                if (node.has("id")) {
                    // server 主动 requests(id 存在,需要响应但本轮不支持)
                    String method = node.path("method").asText("unknown");
                    System.err.println("[推送] server 请求未响应: " + method + "(未来支持,notes/42 D2)");
                } else {
                    // server 主动 notification(无 id)
                    String method = node.path("method").asText("unknown");
                    // R469:tools/list_changed → 重拉清单并触发上层回调(此前只打日志,清单僵死)
                    // 方法名按规范带 notifications/ 前缀,做后缀匹配兼容两种写法
                    if (method.endsWith("tools/list_changed")) {
                        try {
                            List<ToolSpec> fresh = refreshTools();
                            System.err.println("[推送] " + method + ": 工具清单已刷新("
                                    + fresh.size() + " 个)");
                            Runnable cb = onToolsChanged;
                            if (cb != null) {
                                try {
                                    cb.run();
                                } catch (RuntimeException callbackFailure) {
                                    // 清单已经更新，观察者失败不能中止接下来的工具调用。
                                    System.err.println("[推送] 工具清单变更回调失败: "
                                            + callbackFailure.getClass().getSimpleName());
                                }
                            }
                        } catch (IOException refreshFailed) {
                            recordError("tools/list 刷新失败: " + refreshFailed.getMessage());
                            System.err.println("[推送] 工具清单刷新失败,保留旧清单: "
                                    + refreshFailed.getMessage());
                        }
                        continue;
                    }
                    System.err.println("[推送] " + method + ": " + node.path("params"));
                }
            } catch (IOException ignored) {
                System.err.println("[推送] 无法解析: " + data);
            }
        }
    }

    /** R469:server 侧工具清单变更回调(上层重建注册表用)。 */
    private volatile Runnable onToolsChanged;

    /** 注册清单变更回调(每次变更触发一次;在推送消费线程上同步执行,须快速返回)。 */
    public void onToolsChanged(Runnable callback) {
        this.onToolsChanged = callback;
    }

    /**
     * 会话过期(404)自愈:清会话 → 重新握手 → 重试一次(审查 §3.3,round 508)。
     *
     * <p>{@code HttpTransport} 在"携带会话却收到 404"时抛
     * {@link HttpTransport.SessionExpiredException},但此前全仓无捕获点 —— server 重启或
     * 会话 TTL 到期后每次调用都失败,恢复手段只剩重启 CLI。这里捕获后清掉过期会话并重新
     * {@code initialize}(会拿到新 session id),再重试一次。
     *
     * @throws IOException 重试仍失败,或重握手本身失败
     */
    private JsonNode rpcCall(String method, JsonNode params) throws IOException {
        long t0 = System.nanoTime();
        try {
            JsonNode result = doRpcCallWithSessionHeal(method, params);
            lastLatencyMs = (System.nanoTime() - t0) / 1_000_000;
            lastError = null; // R514:成功即清空,面板回到"正常"
            return result;
        } catch (IOException e) {
            lastLatencyMs = -1;
            recordError(method + ": " + e.getMessage());
            throw e;
        }
    }

    /** 见 {@link #rpcCall}:会话过期(404)时清会话 + 重新 initialize + initialized 通知 + 重试一次。 */
    private JsonNode doRpcCallWithSessionHeal(String method, JsonNode params) throws IOException {
        try {
            return rpc.call(method, params);
        } catch (HttpTransport.SessionExpiredException expired) {
            rehandshake();
            return rpc.call(method, params);
        }
    }

    /** R514:记录最近一次失败(截断 200 字符,面板展示用,不影响重试/裁决)。 */
    private void recordError(String message) {
        String msg = message == null ? "未知错误" : message;
        lastError = msg.length() > 200 ? dev.jclaudecode.tool.TruncateService.safeCut(msg, 200) + "…" : msg;
    }

    /**
     * R514:/mcp 面板用单行摘要(状态/传输/清单规模/最近调用延迟/最近错误)。
     *
     * <p>传输类型按实现判认(stdio/http);lastError 仅反映<b>最近一次</b>传输或协议层
     * 失败,成功调用即清空 —— 它是"当前健康度"信号,不是历史日志(历史在应用日志里)。
     */
    public String describe() {
        String kind = transport == null ? "无"
                : transport instanceof StdioTransport ? "stdio"
                : transport instanceof HttpTransport ? "http"
                : transport.getClass().getSimpleName();
        StringBuilder sb = new StringBuilder("[").append(serverName).append("] ")
                .append(closed ? "已关闭" : "已连接").append('(').append(kind).append(")")
                .append(" 工具 ").append(tools.size());
        if (hasResources) {
            sb.append(" · 资源 ").append(resources.size())
                    .append(resourceTemplates.isEmpty() ? "" : "+" + resourceTemplates.size() + "模板");
        }
        if (hasPrompts) {
            sb.append(" · 提示词 ").append(prompts.size());
        }
        sb.append(" · 最近调用 ").append(lastLatencyMs >= 0 ? lastLatencyMs + "ms" : "尚未发生");
        if (lastError != null) {
            sb.append(" · 最近错误: ").append(lastError);
        }
        return sb.toString();
    }

    /** 见 {@link #rpcCall}:清会话 + 重新 initialize + initialized 通知。 */
    private void rehandshake() throws IOException {
        transport.resetSession();
        JsonNode initResult = rpc.call("initialize", initParams());
        // 与首次握手同口径:新会话也要带上协商出的协议版本
        transport.setProtocolVersion(initResult.path("protocolVersion").asText(PROTOCOL_VERSION));
        rpc.notify("notifications/initialized", null);
    }

    /** R469:重拉 {@code tools/list} 并替换本地清单。
     *
     * @return 刷新后的工具列表(不可变)
     * @throws IOException 拉取失败(网络/子进程故障;失败时保留旧清单)
     */
    public synchronized List<ToolSpec> refreshTools() throws IOException {
        JsonNode listResult = rpcCall("tools/list", null);
        List<ToolSpec> fresh = new ArrayList<>();
        for (JsonNode tool : listResult.path("tools")) {
            fresh.add(new ToolSpec(
                    tool.path("name").asText(),
                    tool.path("description").asText(""),
                    tool.path("inputSchema")));
        }
        this.tools = List.copyOf(fresh);
        return this.tools;
    }

    /**
     * R470:server 连接是否可用(close 后即为死连接)。
     * 死连接上的工具调用给模型可读提示而非原始堆栈。
     */
    public boolean alive() {
        return !closed;
    }

    /**
     * 调用服务端工具。
     *
     * <p>注意 MCP 的 {@code isError} 是<b>响应体里的业务失败标记</b>,不是协议错误:
     * 工具执行失败时 HTTP/JSON-RPC 层面仍然是成功的,所以这里主动把它翻译成异常,
     * 让上层不必每次都去检查 {@code isError}。
     *
     * @param name 服务端原始工具名(不含 server 名前缀)
     * @param arguments 工具入参;非对象(含 null)时被忽略,等价于无参调用
     * @return 工具结果里所有 text 块按换行拼接的文本
     * @throws IOException 传输或协议层错误
     * @throws McpProtocolException 工具返回 {@code isError=true}
     */
    public String callTool(String name, JsonNode arguments) throws IOException {
        drainPush(); // round 41 / notes/42 D1:消费 server 主动推送
        ObjectNode params = JsonNodeFactory.instance.objectNode();
        params.put("name", name);
        if (arguments != null && arguments.isObject()) {
            params.set("arguments", arguments);
        }
        JsonNode result = rpcCall("tools/call", params);
        if (result.path("isError").asBoolean(false)) {
            throw new McpProtocolException("MCP 工具执行失败: " + flattenText(result));
        }
        return flattenText(result);
    }

    /**
     * 读资源内容(仅消费 text 块;blob/二进制跳过并计数,ADR-010 §4)。
     *
     * <p>被跳过的块会在结果末尾追加一行说明,而不是静默丢弃——
     * 让模型/用户知道"内容不完整",避免把它当成完整资料去推理。
     *
     * @param uri 资源 URI
     * @return 资源文本;无文本块时为空串
     * @throws IOException 传输或协议层错误(如资源不存在)
     */
    public String readResource(String uri) throws IOException {
        drainPush(); // round 41 / notes/42 D1
        ObjectNode params = JsonNodeFactory.instance.objectNode();
        params.put("uri", uri);
        // R543(P2-2)：改走带会话自愈 + 记账的 rpcCall。此前只有 tools/call、tools/list 封了
        // SessionExpiredException 自愈（R508），resources/read 与 prompts/get 仍直调裸 RPC ——
        // server 重启/会话 TTL 到期后这两个入口会永久失败，而面板还显示“正常”（lastError 未记）。
        JsonNode result = rpcCall("resources/read", params);
        StringBuilder sb = new StringBuilder();
        int skipped = 0;
        for (JsonNode block : result.path("contents")) {
            String text = block.path("text").asText(null);
            if (text != null) {
                if (!sb.isEmpty()) {
                    sb.append('\n');
                }
                sb.append(text);
            } else if (block.has("blob")) {
                skipped++;
            }
        }
        if (skipped > 0) {
            if (!sb.isEmpty()) {
                sb.append('\n');
            }
            sb.append("(含 ").append(skipped).append(" 个非文本块,已跳过)");
        }
        return sb.toString();
    }

    /**
     * 取提示词模板的渲染结果(仅消费 text 消息;image/audio 等非文本跳过,ADR-010 §4)。
     *
     * <p>消息带 role 时会加 {@code [role]} 前缀:渲染结果通常被整段塞进提示词,
     * 保留角色标记才能维持原本的对话结构。
     *
     * @param name 提示词名称,取自 {@link #prompts()}
     * @param arguments 模板参数;非对象(含 null)时被忽略
     * @return 渲染后的文本;无文本消息时为空串
     * @throws IOException 传输或协议层错误(如模板名不存在、缺必填参数)
     */
    public String getPrompt(String name, JsonNode arguments) throws IOException {
        drainPush(); // round 41 / notes/42 D1
        ObjectNode params = JsonNodeFactory.instance.objectNode();
        params.put("name", name);
        if (arguments != null && arguments.isObject()) {
            params.set("arguments", arguments);
        }
        // R543(P2-2)：同 readResource，走带自愈与记账的入口
        JsonNode result = rpcCall("prompts/get", params);
        StringBuilder sb = new StringBuilder();
        int skipped = 0;
        for (JsonNode message : result.path("messages")) {
            JsonNode content = message.path("content");
            String type = content.path("type").asText("");
            if ("text".equals(type)) {
                if (!sb.isEmpty()) {
                    sb.append('\n');
                }
                String role = message.path("role").asText("");
                if (!role.isBlank()) {
                    sb.append('[').append(role).append("] ");
                }
                sb.append(content.path("text").asText(""));
            } else if ("resource".equals(type)) {
                // 内嵌资源:递归取 text
                JsonNode res = content.path("resource");
                String resText = res.path("text").asText(null);
                if (resText != null) {
                    if (!sb.isEmpty()) {
                        sb.append('\n');
                    }
                    sb.append(resText);
                } else if (res.has("blob")) {
                    skipped++;
                }
            } else {
                skipped++;
            }
        }
        if (skipped > 0) {
            if (!sb.isEmpty()) {
                sb.append('\n');
            }
            sb.append("(含 ").append(skipped).append(" 个非文本消息块,已跳过)");
        }
        return sb.toString();
    }

    /**
     * 展平 MCP 的 {@code result.content} 数组:只取 type=text 的块,按换行拼接。
     *
     * <p>约定:非数组(字段缺失或类型不符)时返回空串而不是抛异常——
     * 工具结果形态由 server 决定,形态不符应当"降级为空"而非让整个调用失败。
     *
     * @param result {@code tools/call} 的 result 节点
     * @return 所有 text 块拼接的文本;无文本块时为空串
     */
    static String flattenText(JsonNode result) {
        StringBuilder sb = new StringBuilder();
        JsonNode content = result.path("content");
        if (content.isArray()) {
            for (JsonNode block : content) {
                if ("text".equals(block.path("type").asText())) {
                    if (!sb.isEmpty()) {
                        sb.append('\n');
                    }
                    sb.append(block.path("text").asText());
                }
            }
        }
        return sb.toString();
    }

    /**
     * 关闭底层传输(继而关闭子进程或 HTTP 连接)。
     *
     * <p>未做额外清理:会话终止等语义由传输实现自行处理(见 {@code HttpTransport#close})。
     *
     * @throws IOException 关闭过程中的传输错误
     */
    @Override
    public void close() throws IOException {
        closed = true;
        rpc.close();
    }
}