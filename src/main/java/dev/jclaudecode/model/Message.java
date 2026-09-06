package dev.jclaudecode.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 一条对话消息:角色 + 内容块列表。
 *
 * 学习依据:docs/notes/01 —— loop 里发给模型的最小单元就是
 * {role, content[]},assistant 的 tool_use 与 user 的 tool_result 都是 content 成员。
 */
public final class Message {

    private final Role role;
    private final List<ContentBlock> content;

    public Message(Role role, List<ContentBlock> content) {
        this.role = role;
        this.content = List.copyOf(content);
    }

    public Message(Role role, ContentBlock... blocks) {
        this(role, Arrays.asList(blocks));
    }

    public static Message userText(String text) {
        return new Message(Role.USER, new ContentBlock.Text(text));
    }

    public static Message assistant(List<ContentBlock> blocks) {
        return new Message(Role.ASSISTANT, blocks);
    }

    public Role role() {
        return role;
    }

    public List<ContentBlock> content() {
        return content;
    }

    /** 转成 Anthropic Messages API 的消息 JSON(会话落盘与请求共用同一格式)。 */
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
