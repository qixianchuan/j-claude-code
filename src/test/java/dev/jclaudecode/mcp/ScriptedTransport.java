package dev.jclaudecode.mcp;

import java.util.ArrayList;
import java.util.List;

/** 测试脚本化传输:发送记录到 sent,接收从预设响应队列弹出(ADR-006 可注入传输)。 */
final class ScriptedTransport implements Transport {

    final List<String> responses = new ArrayList<>();
    final List<String> sent = new ArrayList<>();
    private int cursor;

    @Override
    public void send(String jsonLine) {
        sent.add(jsonLine);
    }

    @Override
    public String receiveLine() {
        return responses.get(cursor++);
    }

    @Override
    public void close() {
    }
}