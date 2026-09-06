package dev.jclaudecode.mcp;

import java.util.ArrayList;
import java.util.List;

/**
 * SSE 帧解析器(notes/20 §4.5,ADR-009):
 * 把逐行输入流解析为 SSE 事件。事件以空行分隔;data: 行可多条(以 \n 拼接);
 * 忽略以 ":" 开头的注释行。本协议事件 data 即 JSON-RPC 消息文本。
 *
 * 纯函数、无状态:每次喂一行,产出完整事件时回调。与 AnthropicProvider 的
 * SSE 解析保持独立(事件语义不同,notes/20 §4.5 决策)。
 */
public final class SseFrameParser {

    /** 一个已完成的 SSE 事件。 */
    public record SseEvent(String data) {
    }

    private final List<String> dataLines = new ArrayList<>();
    private String eventType = "";

    public SseFrameParser() {
    }

    /**
     * 喂一行(不含行尾符)。返回解析出的完整事件;当前帧未完成时返回 null。
     * 返回后内部状态已清理,可继续喂下一帧。
     */
    public SseEvent feedLine(String line) {
        if (line == null) {
            return null;
        }
        if (line.isEmpty()) {
            // 空行 = 帧结束;无 data 的帧丢弃
            if (dataLines.isEmpty()) {
                return null;
            }
            String data = String.join("\n", dataLines);
            dataLines.clear();
            eventType = "";
            return new SseEvent(data);
        }
        if (line.startsWith(":")) {
            return null; // 注释行
        }
        int colon = line.indexOf(':');
        String field = colon < 0 ? line : line.substring(0, colon);
        String value = colon < 0 ? "" : line.substring(colon + 1);
        if (value.startsWith(" ")) {
            value = value.substring(1);
        }
        switch (field) {
            case "event" -> eventType = value;
            case "data" -> dataLines.add(value);
            default -> {
                // id/retry/未知字段:忽略
            }
        }
        return null;
    }

    /** 是否处于半帧状态(有 data 已收但未收到空行)。 */
    public boolean hasPartialFrame() {
        return !dataLines.isEmpty();
    }

    public String eventType() {
        return eventType;
    }
}
