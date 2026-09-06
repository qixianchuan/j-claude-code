package dev.jclaudecode.model;

/** 对话角色。Anthropic Messages API 仅支持 user / assistant 两种消息角色。 */
public enum Role {
    USER,
    ASSISTANT;

    public String apiName() {
        return name().toLowerCase();
    }
}
