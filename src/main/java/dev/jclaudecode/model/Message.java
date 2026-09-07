package dev.jclaudecode.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 一条对话消息:角色 + 内容块列表,即 {@code {role, content[]}}。
 *
 * <p><b>不变量</b>:
 * <ul>
 *   <li>{@code role} 非 null;</li>
 *   <li>{@code content} 是不可变列表(构造时用 {@link List#copyOf} 拷贝)。
 *       元素本身也不可变——{@link ContentBlock} 的四个实现都是 record。
 *       因此整条消息是事实不可变的,可以安全地在 worker 线程与渲染线程之间传递,
 *       也可以直接放进 {@code Session} 的内存列表而不必再包一层防御性拷贝;</li>
 *   <li>{@code content} 允许为空列表,但不允许含 null 元素
 *       ({@link List#copyOf} 对 null 元素抛 {@link NullPointerException})。</li>
 * </ul>
 *
 * <p><b>为什么内容用"块列表"而不是一个字符串</b>:一轮 assistant 回复可能同时包含
 * 自然语言说明和一个或多个工具调用请求(即 {@code [Text, ToolUse, Text, ToolUse]}),
 * 而一轮 user 输入可能是"把这几个工具的执行结果喂回去"(即多个 {@code ToolResult} 块)。
 * 用字符串承载就必须引入私有分隔符再做解析,既脆弱又无法与 API 线格式对齐。
 * 用块列表则 {@link #toJsonNode()} 的输出可以直接作为请求体成员。
 *
 * <p><b>为什么模型要保持"中立"</b>:见 {@link ContentBlock} 的类注释。
 * 本类同样不依赖任何厂商 SDK 类型,只保证 {@link #toJsonNode()} 的输出与
 * Anthropic Messages API 的消息形态兼容;将来接入 OpenAI 等其它厂商时,
 * 只需在 provider 层做一次线格式映射,loop / tool / session 三层无需改动。
 *
 * <p><b>协作方</b>:{@link ContentBlock}、{@link Role};
 * {@code dev.jclaudecode.loop.AgentLoop}(组装与消费)、
 * {@code dev.jclaudecode.session.Session}(JSONL 持久化)。
 *
 * 学习依据:docs/notes/01 —— loop 里发给模型的最小单元就是
 * {role, content[]},assistant 的 tool_use 与 user 的 tool_result 都是 content 成员。
 */
public final class Message {

    private final Role role;
    private final List<ContentBlock> content;

    /**
     * 构造一条消息。
     *
     * @param role    消息角色;不允许为 {@code null}
     * @param content 内容块列表;会被 {@link List#copyOf} 拷贝,因此调用方后续修改原列表
     *                不会影响本消息;元素不允许为 {@code null}
     * @throws NullPointerException 若 {@code role} 为 {@code null},或 {@code content}
     *                              本身/其中任一元素为 {@code null}
     */
    public Message(Role role, List<ContentBlock> content) {
        this.role = role;
        this.content = List.copyOf(content);
    }

    /**
     * 变参形式构造一条消息。
     *
     * @param role   消息角色
     * @param blocks 内容块(按顺序);不允许为 {@code null}
     * @throws NullPointerException 若 {@code blocks} 或其任一元素为 {@code null}
     */
    public Message(Role role, ContentBlock... blocks) {
        this(role, Arrays.asList(blocks));
    }

    /**
     * 快捷构造一条纯文本的 user 消息。
     *
     * @param text 用户输入文本
     * @return 角色为 {@link Role#USER}、含单个 {@link ContentBlock.Text} 块的消息
     */
    public static Message userText(String text) {
        return new Message(Role.USER, new ContentBlock.Text(text));
    }

    /**
     * 快捷构造一条 assistant 消息。
     *
     * @param blocks 助手输出的内容块(通常混合 {@link ContentBlock.Text} 与
     *               {@link ContentBlock.ToolUse});会被拷贝,不允许含 null
     * @return 角色为 {@link Role#ASSISTANT} 的消息
     * @throws NullPointerException 若 {@code blocks} 或其任一元素为 {@code null}
     */
    public static Message assistant(List<ContentBlock> blocks) {
        return new Message(Role.ASSISTANT, blocks);
    }

    /**
     * 本条消息的角色。
     *
     * @return 角色枚举,非 {@code null}
     */
    public Role role() {
        return role;
    }

    /**
     * 内容块列表(不可变视图)。
     *
     * @return 构造时拷贝的不可变列表;调用方无法通过该引用增删元素
     */
    public List<ContentBlock> content() {
        return content;
    }

    /**
     * 转成 Anthropic Messages API 的消息 JSON(会话落盘与请求共用同一格式)。
     *
     * <p>输出形态为 {@code {"role": <apiName>, "content": [ ...块... ]}},
     * 其中 {@code role} 取 {@link Role#apiName()}(即 {@code user} / {@code assistant})。
     * 同一份输出既用于组装请求体,也用于写会话 JSONL,因此解析端
     * ({@code Session.parseMessage})只需处理这一种格式。
     *
     * @return 消息 JSON 对象;永不返回 {@code null}
     */
    public JsonNode toJsonNode() {
        ArrayNode blocks = JsonNodeFactory.instance.arrayNode();
        for (ContentBlock block : content) {
            blocks.add(block.toJsonNode());
        }
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        node.put("role", role.apiName());
        node.set("content", blocks);
        return node;
    }
}
