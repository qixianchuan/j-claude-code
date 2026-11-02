package dev.jclaudecode.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.jclaudecode.loop.ToolObserver;

import java.io.PrintStream;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

/**
 * 无头模式输出通道(notes/333,学自 soloncode-ref {@code docs/run-headless-mode.md} 的
 * text / json / stream-json 三格式约定,事件形态对齐 Claude Code 的 stream-json)。
 *
 * <p><b>为什么让输出器同时实现 {@link ToolObserver}</b>:工具事件与文本增量本来就是
 * 两条独立回调(文本走 {@code AgentLoop.runOnce} 的 delta 消费者,工具走 observer),
 * 如果各写一份输出逻辑,三种格式就要交叉出六套分支。合成一个对象后,
 * "格式"只有一处判断,事件顺序也天然统一。</p>
 *
 * <p><b>线程安全</b>:{@code AgentLoop} 会把只读工具并发执行,observer 回调可能同时从
 * 多个虚拟线程进来,故全部写操作与待配对队列都收在同一把锁内。</p>
 *
 * <p><b>刻意取舍</b>:
 * <ul>
 *   <li>{@code tool_use} 事件在 {@code onToolEnd} 时才发出——因为 {@code onToolStart}
 *       拿不到配对的 tool_use id,先发就没有 id 可填。代价是"文本增量可能排在它前面的
 *       那个 tool_use 之前",事件配对关系仍然正确。</li>
 *   <li>默认格式保持 json(与 notes/333 之前的单行 JSON 完全一致),不因新增格式而破坏
 *       既有的 CI 消费方。</li>
 *   <li>不带 soloncode 那个"stream-json 必须配 --verbose 才流"的开关——本仓没有
 *       verbose 概念,再引入一层静默降级只会让人踩坑。</li>
 * </ul>
 */
public final class HeadlessOutput implements ToolObserver {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final String format;
    private final PrintStream out;
    private final String sessionId;
    private final String model;
    private final List<String> tools;
    private final dev.jclaudecode.llm.UsageTracker usage;
    private final long startedNanos = System.nanoTime();

    private final Object lock = new Object();
    /** 已开始、尚未结束的工具调用(onToolStart 入、onToolEnd 出),用于补 tool_use 的 input。 */
    private final Deque<Pending> pending = new ArrayDeque<>();
    /** 同名并发工具的 id 配对队列(审查批次 10 严重 2)。 */
    private final Deque<PendingById> pendingById = new ArrayDeque<>();
    private final StringBuilder text = new StringBuilder();

    private record Pending(String toolName, JsonNode input) {
    }

    /** 同 {@link #Pending},但带 tool_use id,供并发同名工具精确配对。 */
    private record PendingById(String toolName, String toolUseId, JsonNode input) {
    }

    /**
     * 带 id 的开始回调(审查批次 10 严重 2):按 tool_use id 配对,而不是按工具名。
     *
     * <p>{@code AgentLoop} 会并发执行只读工具,同一批里两个同名工具的 onToolEnd
     * 到达顺序<b>不保证</b>与提交顺序一致(见 ToolObserver 的并发契约)。只按名字
     * 配对时,先结束的那条会领走另一条的 input,于是流里的
     * {@code tool_use.id} 与 {@code input} 张冠李戴 —— CI 消费方读到的是
     * "id=B 却带着 A 的参数"。
     */
    @Override
    public void onToolStartWithId(String toolName, String toolUseId, JsonNode input) {
        synchronized (lock) {
            pendingById.add(new PendingById(toolName, toolUseId, input));
        }
    }

    @Override
    public void onToolStart(String toolName, JsonNode input) {
        // 合成事件(无 id)退回按名字配对,行为与修复前一致
        synchronized (lock) {
            pending.add(new Pending(toolName, input));
        }
    }

    /**
     * @param format    {@code text} / {@code json} / {@code stream-json}
     * @param out       输出流(测试可注入 ByteArrayOutputStream)
     * @param sessionId 会话 id,写入 init 与 result 事件;可空
     * @param model     模型展示名,写入 init 事件;可空
     * @param tools     工具名清单,写入 init 事件
     */
    public HeadlessOutput(String format, PrintStream out, String sessionId, String model,
                          List<String> tools) {
        this(format, out, sessionId, model, tools, null);
    }

    /**
     * @param usage 用量累计器;非 null 时 result 事件会带上 {@code metrics} 与
     *              {@code total_cost_usd}(对齐 soloncode-ref / Claude Code 的 result 事件)
     */
    public HeadlessOutput(String format, PrintStream out, String sessionId, String model,
                          List<String> tools, dev.jclaudecode.llm.UsageTracker usage) {
        this.format = format;
        this.out = out;
        this.sessionId = sessionId;
        this.model = model;
        this.tools = tools == null ? List.of() : tools;
        this.usage = usage;
    }

    boolean isStream() {
        return Cli.FORMAT_STREAM_JSON.equals(format);
    }

    /** 执行开始:仅 stream-json 输出 {@code system/init} 事件。 */
    public void init() {
        if (!isStream()) {
            return;
        }
        ObjectNode ev = MAPPER.createObjectNode();
        ev.put("type", "system");
        ev.put("subtype", "init");
        ev.put("session_id", sessionId);
        ev.put("model", model);
        ev.put("version", Cli.VERSION);
        ev.set("tools", MAPPER.valueToTree(tools));
        emit(ev);
    }

    /** 文本增量:三种格式都累积(供 result 使用),stream-json 额外逐段输出。 */
    public void text(String delta) {
        if (delta == null || delta.isEmpty()) {
            return;
        }
        synchronized (lock) {
            text.append(delta);
            if (isStream()) {
                emit(assistantText(delta));
            }
        }
    }

    @Override
    public void onToolEnd(String toolName, String toolUseId, boolean success, String resultPreview) {
        synchronized (lock) {
            // 两条队列都要清:非流式不产出事件,但不能留下待配对项
            JsonNode byId = takeInputById(toolUseId);
            JsonNode input = byId != null ? byId : takeInput(toolName);
            if (!isStream()) {
                return;
            }
            ObjectNode use = MAPPER.createObjectNode();
            use.put("type", "assistant");
            ObjectNode msg = use.putObject("message");
            var content = msg.putArray("content");
            ObjectNode block = content.addObject();
            block.put("type", "tool_use");
            block.put("id", toolUseId);
            block.put("name", toolName);
            block.set("input", input == null || input.isMissingNode()
                    ? MAPPER.createObjectNode() : input);
            emit(use);

            ObjectNode res = MAPPER.createObjectNode();
            res.put("type", "user");
            var rc = res.putObject("message").putArray("content");
            ObjectNode rb = rc.addObject();
            rb.put("type", "tool_result");
            rb.put("tool_use_id", toolUseId);
            rb.put("content", resultPreview == null ? "" : resultPreview);
            rb.put("is_error", !success);
            emit(res);
        }
    }

    @Override
    public void onCompaction(String summaryPreview, int preservedMessages) {
        synchronized (lock) {
            if (!isStream()) {
                return;
            }
            ObjectNode ev = MAPPER.createObjectNode();
            ev.put("type", "system");
            ev.put("subtype", "compaction");
            ev.put("summary", summaryPreview == null ? "" : summaryPreview);
            ev.put("preserved_messages", preservedMessages);
            emit(ev);
        }
    }

    /** 执行结束:按格式输出最终结果,并返回该给的退出码(由调用方决定如何使用)。 */
    public void result(String finalText, String stopReason, int toolTurns) {
        synchronized (lock) {
            String body = finalText != null ? finalText : text.toString();
            if (Cli.FORMAT_TEXT.equals(format)) {
                out.println(body);
                return;
            }
            if (isStream()) {
                ObjectNode ev = MAPPER.createObjectNode();
                ev.put("type", "result");
                ev.put("result", body);
                ev.put("session_id", sessionId);
                // 超预算也是"跑完了但要告警":is_error 让 CI 一眼看出这不是正常完成
                ev.put("is_error", "budget_exceeded".equals(stopReason));
                ev.put("stop_reason", stopReason);
                ev.put("tool_turns", toolTurns);
                ev.put("duration_ms", elapsedMillis());
                if (usage != null) {
                    ObjectNode metrics = ev.putObject("metrics");
                    metrics.put("input_tokens", usage.totalInput());
                    metrics.put("output_tokens", usage.totalOutput());
                    metrics.put("total_tokens", usage.totalInput() + usage.totalOutput());
                    metrics.put("turns", usage.turns());
                    metrics.put("estimated_turns", usage.estimatedTurns());
                    double cost = usage.costUsd();
                    if (cost >= 0) {
                        ev.put("total_cost_usd", cost);
                    }
                }
                emit(ev);
                return;
            }
            // 默认 json：与 notes/333 之前完全一致的单行结构,保证既有 CI 消费方不破。
            // R544(P1-1)：改走 Jackson —— 上一行手写的 {@code Cli.escape} 只转义 `\n \r \t`,
            // 而 JSON 要求**所有** U+0000–U+001F 都转义：工具输出带颜色（ESC）被模型复述后，
            // 默认出口就产出非法 JSON（实测 Jackson 解析报 JsonParseException），而退出码仍是 0
            // ——静默错误向下游传导。本类的 stream-json 路径早已用 ObjectNode，同一个类里两种口径。
            ObjectNode json = MAPPER.createObjectNode();
            json.put("stopReason", stopReason == null ? "" : stopReason);
            json.put("toolTurns", toolTurns);
            json.put("text", body == null ? "" : body);
            out.println(json.toString());
        }
    }

    /** 执行出错:stream-json 走事件通道,其余沿用旧的 stderr 文案。 */
    public void error(String message) {
        String msg = message == null ? "" : message;
        synchronized (lock) {
            if (isStream()) {
                ObjectNode ev = MAPPER.createObjectNode();
                ev.put("type", "error");
                ev.put("error", msg);
                emit(ev);
            } else {
                System.err.println("错误: " + msg);
            }
        }
    }

    // ---- 内部 ----

    private JsonNode takeInput(String toolName) {
        for (var it = pending.iterator(); it.hasNext(); ) {
            Pending p = it.next();
            if (p.toolName().equals(toolName)) {
                it.remove();
                return p.input();
            }
        }
        return null;
    }

    /**
     * 按 tool_use id 精确取 input(审查批次 10 严重 2)。
     *
     * <p>找不到就返回 null(调用方回退到按名字取),不抛异常 —— 合成事件没有 id,
     * 或观察者被替换过,都可能落到这里。
     */
    private JsonNode takeInputById(String toolUseId) {
        if (toolUseId == null) {
            return null;
        }
        for (var it = pendingById.iterator(); it.hasNext(); ) {
            PendingById p = it.next();
            if (toolUseId.equals(p.toolUseId())) {
                it.remove();
                return p.input();
            }
        }
        return null;
    }

    private ObjectNode assistantText(String delta) {
        ObjectNode ev = MAPPER.createObjectNode();
        ev.put("type", "assistant");
        var content = ev.putObject("message").putArray("content");
        ObjectNode block = content.addObject();
        block.put("type", "text");
        block.put("text", delta);
        return ev;
    }

    private long elapsedMillis() {
        return (System.nanoTime() - startedNanos) / 1_000_000L;
    }

    /** 单行 JSON 输出(不换行、不含真实换行),并 flush 保证流式消费方及时收到。 */
    private void emit(ObjectNode ev) {
        try {
            out.println(MAPPER.writeValueAsString(ev));
            out.flush();
        } catch (RuntimeException | com.fasterxml.jackson.core.JsonProcessingException e) {
            // 观察者回调不允许抛异常打断工具执行(见 ToolObserver 契约),降级为 stderr
            System.err.println("[警告] 无头事件序列化失败: " + e.getMessage());
        }
    }
}
