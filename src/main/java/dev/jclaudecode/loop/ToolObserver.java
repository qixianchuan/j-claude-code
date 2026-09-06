package dev.jclaudecode.loop;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * 工具执行观察者(FR-30:让 CLI 显示"正在执行工具…")。
 * headless 模式可借此输出结构化工具事件。
 */
public interface ToolObserver {

    void onToolStart(String toolName, JsonNode input);

    void onToolEnd(String toolName, String toolUseId, boolean success, String resultPreview);
    /** 上下文压缩发生后的回调(v0.2,FR-07b);默认空实现,不影响已有观察者。 */
    default void onCompaction(String summaryPreview, int preservedMessages) {
    }

    static ToolObserver noop() {
        return new ToolObserver() {
            @Override
            public void onToolStart(String toolName, JsonNode input) {
            }

            @Override
            public void onToolEnd(String toolName, String toolUseId, boolean success, String resultPreview) {
            }
        };
    }
}
