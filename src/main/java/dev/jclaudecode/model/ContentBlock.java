package dev.jclaudecode.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * 消息内容块:对应 Anthropic Messages API 中 {@code content} 数组的成员,
 * 是 agent loop 里最小的语义单元。
 *
 * <p><b>形态：sealed 接口 + 六个 record 实现</b>。本类型是 {@code sealed interface}，
 * 只允许 {@link Text}、{@link Thinking}、{@link Redacted}、{@link Image}、{@link ToolUse}、
 * {@link ToolResult} 六个实现（见 {@code permits} 子句，均在同一个源文件中定义）。
 * 选 sealed 而非普通接口+实现类，是为了让“内容块有哪些种类”在编译期封闭：{@code switch}
 * 可以穷尽匹配而不必写兜底分支，将来新增一种块类型时所有匹配点会同时报编译错误，
 * 不会出现“静默漏处理”。（旧注释写“四个 record”，与 permits 已不一致达两轮）
 * 六个实现用 record 而非普通类，是因为它们都是不可变的值对象——
 * 消息会在 worker 线程产生、主线程渲染、并序列化落盘,不可变能免除整条链路的同步与防御性拷贝。
 *
 * <p><b>各子类型的语义</b>:
 * <ul>
 *   <li>{@link Text} —— 纯文本。assistant 的自然语言回复、user 的自然语言提问都是它。</li>
 *   <li>{@link Thinking} —— 扩展思考(extended thinking)的思考过程文本。
 *       Anthropic 开启 {@code /effort} 后会产出该块，且必带 {@code signature}（加密推理）；
 *       多轮与 tool-use 回传时两者都要原样带回，否则 400（见 {@link Thinking} 注释与 R543）。</li>
 *   <li>{@link Redacted} —— 被安全策略略去的思考块，{@code data} 不透明密文，同样需原样回传。</li>
 *   <li>{@link ToolUse} —— assistant 侧发出的工具调用请求。携带 {@code id},{@code name}
 *       与结构化入参 {@code input},模型据此"请求执行某个工具"。</li>
 *   <li>{@link ToolResult} —— user 侧喂回的工具执行结果。必须回填对应 {@link ToolUse} 的
 *       {@code id}({@code tool_use_id}),模型靠这个 id 把结果和请求配对。</li>
 * </ul>
 *
 * <p><b>为什么模型要"中立"</b>。这里的"中立"指:本类型是本项目自己的领域模型,
 * 不引入任何厂商 SDK 的类型。但四个子类型的 JSON 形态({@code type} 字段取值
 * {@code text / thinking / tool_use / tool_result})刻意与 Anthropic Messages API 保持一致,
 * 原因是:
 * <ul>
 *   <li>agent loop 与会话转写共用同一份形态,{@link #toJsonNode()} 的输出既能直接进请求体,
 *       也能直接落 JSONL,回放时不需要二次翻译;</li>
 *   <li>将来接 OpenAI 时,只需在 provider 层把这四个 JSON 形态映射成 OpenAI 的
 *       {@code content}/{@code tool_calls} 形态,领域层(loop / tool / session)零改动。
 *       若现在就把领域模型绑死到某一家的 SDK 类型上,接入第二家就要改穿全栈。</li>
 * </ul>
 * 也就是说:命名与不变量是自己的,线格式(wire format)是兼容 Anthropic 的。
 *
 * <p><b>协作方</b>:{@link Message}(容器,持有一组内容块)、
 * {@code dev.jclaudecode.llm} 的 provider 层(序列化进请求 / 从响应解析)、
 * {@code dev.jclaudecode.session.Session}(JSONL 落盘与恢复)。
 *
 * 学习依据:docs/notes/01 —— SDK 消息生命周期里 assistant 的 content blocks
 * (text / tool_use)与 user 侧喂回的 tool_result,是 agent loop 的最小数据单元。
 */
public sealed interface ContentBlock
        permits ContentBlock.Text,
                ContentBlock.Thinking,
                ContentBlock.Redacted,
                ContentBlock.ToolUse,
                ContentBlock.ToolResult,
                ContentBlock.Image {

    /**
     * 序列化为 Anthropic Messages API 的 {@code content} 数组成员(JSON 对象)。
     *
     * <p>各实现必须写出 {@code type} 字段,取值分别为
     * {@code text} / {@code thinking} / {@code tool_use} / {@code tool_result}。
     * 返回值既用于组装 API 请求体,也用于会话 JSONL 落盘(见 {@code Session}),
     * 因此这里的输出就是本项目的持久化线格式,改动需同时考虑历史转写的兼容性。
     *
     * @return 该内容块的 JSON 对象表示;永不返回 {@code null}
     */
    JsonNode toJsonNode();

    /**
     * 纯文本块(assistant 的自然语言回复、user 的自然语言输入)。
     *
     * @param text 文本内容;允许空串(空串会被原样序列化,不会退化成 {@code null})
     */
    record Text(String text) implements ContentBlock {
        @Override
        public JsonNode toJsonNode() {
            return JsonNodeFactory.instance.objectNode().put("type", "text").put("text", text);
        }
    }

    /**
     * 图片块(notes/385,阶段十一 G73):只出现在 <b>user 侧</b>消息里。
     *
     * <p><b>为什么只做 user 侧</b>:Anthropic 的 {@code tool_result} 内容里允许带图片块,
     * 但 OpenAI 的 {@code role:tool} 消息<b>只能</b>是纯文本——若让工具结果携带图片,
     * 双 Provider 就会出现"一边有一边没有"的静默差异。故本仓明确只支持用户侧附件
     * (输入里的 {@code @图片} 展开),工具结果图片不做,边界写在 SRS 与 notes/385。
     *
     * <p><b>线格式</b>:{@link #toJsonNode()} 输出 Anthropic 的 image 块形态
     * ({@code {type:image, source:{type:base64, media_type, data}}}),
     * 与既有内容块一致——持久化用 Anthropic 线格式,OpenAI 侧在 provider 层
     * 映射成 {@code image_url} 的 data URI。
     *
     * <p><b>体积</b>:base64 会让 JSON 膨胀约 4/3。凭证件的解析与限额由
     * {@code AtMention}(白名单 + 单张上限 + 单消息张数上限)把关,
     * token 估算则按"每张图固定成本"计(见 {@code TokenEstimator})。
     *
     * @param mediaType  MIME 类型(如 {@code image/png})
     * @param base64Data 图片字节的 base64(不含 data URI 前缀)
     * @param sourcePath 来源路径(供展示/排障;可为 null)
     */
    record Image(String mediaType, String base64Data, String sourcePath) implements ContentBlock {

        @Override
        public JsonNode toJsonNode() {
            var node = JsonNodeFactory.instance.objectNode();
            node.put("type", "image");
            var source = node.putObject("source");
            source.put("type", "base64");
            source.put("media_type", mediaType == null ? "" : mediaType);
            source.put("data", base64Data == null ? "" : base64Data);
            if (sourcePath != null && !sourcePath.isBlank()) {
                node.put("source_path", sourcePath);
            }
            return node;
        }
    }

    /**
     * 思考块（扩展思考，notes/386）。
     *
     * <p>R543(P0-1)：**必须携带 `signature` 原样回传**。官方对扩展思考的硬契约是
     * “signature 是加密后的完整推理，多轮与 tool-use 回传时必须原样带回”；丢了它，同会话
     * 第二轮起 Anthropic 直接返回 {@code 400 invalid_request_error: Invalid signature in thinking
     * block} —— 而 400 不可重试，等于会话内永久卡死（此前本仓全仓 `signature` 0 命中）。
     *
     * @param thinking  模型的思考过程文本
     * @param signature 加密签名；缺失（旧会话存档/非 Anthropic 源）时为 null，回传时不写该字段
     */
    record Thinking(String thinking, String signature) implements ContentBlock {
    
        /** 兼容构造：无签名（仅用于展示/历史存档，不应出现在回传 Anthropic 的新请求里）。 */
        public Thinking(String thinking) {
            this(thinking, null);
        }
    
        @Override
        public JsonNode toJsonNode() {
            var node = JsonNodeFactory.instance.objectNode().put("type", "thinking")
                    .put("thinking", thinking == null ? "" : thinking);
            // 只在有签名时写：写空串会被服务端当成“篡改过的思考块”拒绝
            if (signature != null && !signature.isEmpty()) {
                node.put("signature", signature);
            }
            return node;
        }
    }
    
    /**
     * 被安全策略略去的思考块（redacted_thinking）。
     *
     * <p>R543(P0-1 同契约)：官方要求与 thinking 一样**原样回传**（`data` 是不透明密文）。
     * 旧实现里它落到 `default -> null` 被整块丢弃，回传时同样会触发 400。
     *
     * @param data 不透明密文（客户端不得尝试解析）
     */
    record Redacted(String data) implements ContentBlock {
        @Override
        public JsonNode toJsonNode() {
            return JsonNodeFactory.instance.objectNode().put("type", "redacted_thinking")
                    .put("data", data == null ? "" : data);
        }
    }

    /**
     * 工具调用请求块(assistant 侧输出):由模型发出,id 用于回填 tool_result。
     *
     * @param id    本次调用的唯一 id;后续 {@link ToolResult} 必须回填同样的值,模型据此配对
     * @param name  工具名(如 {@code Bash}、{@code Read}),对应 {@code ToolRegistry} 里注册的名字
     * @param input 结构化入参;建议用 {@link #withInput(String, String, JsonNode)} 构造以规避 null
     */
    record ToolUse(String id, String name, JsonNode input) implements ContentBlock {

        /**
         * 构造工具调用块,并把缺失的入参规约成空对象。
         *
         * <p>模型在"无参工具"场景下可能不返回 {@code input} 字段,或显式返回 JSON
         * {@code null}。这两种情况若直接透传,下游 {@code node.set("input", null)}
         * 会写出 {@code "input":null},部分模型/网关会拒绝非对象的 input。
         * 因此这里统一替换成空 {@code ObjectNode}。
         *
         * @param id    本次调用的唯一 id
         * @param name  工具名
         * @param input 入参 JSON;可为 {@code null} 或 JSON {@code null}
         * @return 入参保证为 JSON 对象(非 null)的 {@link ToolUse}
         */
        public static ToolUse withInput(String id, String name, JsonNode input) {
            // R544(P2-6)：还得排除 MissingNode。`block.path("input")` 在**字段缺失**时返回的不是
            // null 而是 MissingNode（既不 null 也不 isNull），旧守卫漏它 → 原样存进 record，
            // 回写时 node.set("input", missing) 产出 `"input":null` —— 正是本方法 javadoc
            // 声明要防的形态（“部分模型/网关会拒绝非对象的 input”）。实测：--resume 一条
            // 缺 input 的老会话 → 回写 {"input":null} → 严格网关 400（不重试）→ 会话不可用。
            JsonNode effective = (input == null || input.isNull() || input.isMissingNode())
                    ? JsonNodeFactory.instance.objectNode()
                    : input;
            return new ToolUse(id, name, effective);
        }

        @Override
        public JsonNode toJsonNode() {
            ObjectNode node = JsonNodeFactory.instance.objectNode();
            node.put("type", "tool_use");
            node.put("id", id);
            node.put("name", name);
            node.set("input", input);
            return node;
        }
    }

    /**
     * 工具结果块(user 侧喂回):必须携带对应的 tool_use id。
     * 失败时 isError=true,模型会看到拒绝/错误消息并调整策略。
     *
     * @param toolUseId 对应的 {@link ToolUse#id()};若对不上,模型无法把结果归因到某次调用
     * @param content   结果文本(成功时为工具输出,失败时为错误原因/拒绝理由)
     * @param isError   是否为失败结果;为 {@code true} 时序列化会额外写 {@code is_error}
     */
    record ToolResult(String toolUseId, String content, boolean isError) implements ContentBlock {

        /**
         * 成功结果。
         *
         * @param toolUseId 对应的 {@link ToolUse#id()}
         * @param content   工具输出文本
         * @return {@code isError=false} 的结果块
         */
        public static ToolResult ok(String toolUseId, String content) {
            return new ToolResult(toolUseId, content, false);
        }

        /**
         * 失败结果(工具执行异常,或被权限/plan 模式拒绝)。
         *
         * <p>失败也必须以 tool_result 形式回给模型,而不是丢弃这次调用:
         * Anthropic API 要求每个 tool_use 都对应一个 tool_result,缺失会导致请求被拒;
         * 同时让模型看到具体失败原因,它才有机会改参数重试或换方案。
         *
         * @param toolUseId 对应的 {@link ToolUse#id()}
         * @param content   失败原因(异常信息或拒绝理由)
         * @return {@code isError=true} 的结果块
         */
        public static ToolResult error(String toolUseId, String content) {
            return new ToolResult(toolUseId, content, true);
        }

        @Override
        public JsonNode toJsonNode() {
            ObjectNode node = JsonNodeFactory.instance.objectNode();
            node.put("type", "tool_result");
            node.put("tool_use_id", toolUseId);
            node.put("content", content);
            if (isError) {
                node.put("is_error", true);
            }
            return node;
        }
    }
}
