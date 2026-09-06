package dev.jclaudecode.loop;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * 工具执行观察者(FR-30:让 CLI 显示"正在执行工具…")。
 * headless 模式可借此输出结构化工具事件。
 */
public interface ToolObserver {

    void onToolStart(String toolName, JsonNode input);

    void onToolEnd(String toolName, String toolUseId, boolean success, String resultPreview);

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
