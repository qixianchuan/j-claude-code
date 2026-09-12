package dev.jclaudecode;

import dev.jclaudecode.llm.AssistantTurn;
import dev.jclaudecode.llm.ChatProvider;
import dev.jclaudecode.llm.ProviderInfo;
import dev.jclaudecode.llm.TurnRequest;
import dev.jclaudecode.model.ContentBlock;

import java.io.IOException;
import java.util.List;

/**
 * 测试用 ChatProvider 假件(FR-07b 压缩集成测试):
 * 摘要调用特征 = request.tools() 为空;summaryFails=true 时该调用抛 IOException(测"失败跳过")。
 * 正常调用返回固定文本,不触发任何工具。
 */
public class TestProvider implements ChatProvider {

    public final boolean summaryFails;
    public String mainReply = "处理完成。";
    public String summaryReply = "## Objective\n- 用户目标\n## Work State\n### Completed\n- 已完成若干工作";
    public TurnRequest lastMainRequest;
    /** 最近一次"总结"请求(notes/383 起可断言摘要 prompt 内容;此前只计数,不留请求体)。 */
    public TurnRequest lastSummaryRequest;
    public int mainCalls;
    public int summaryCalls;

    public TestProvider(boolean summaryFails) {
        this.summaryFails = summaryFails;
    }

    @Override
    public ProviderInfo info() {
        return new ProviderInfo("test", "test", "test-model");
    }

    @Override
    public AssistantTurn stream(TurnRequest request, ChatProvider.Listener listener) throws IOException {
        if (request.tools().isEmpty()) {
            summaryCalls++;
            lastSummaryRequest = request;
            if (summaryFails) {
                throw new IOException("模拟总结模型调用失败");
            }
            return new AssistantTurn(List.of(new ContentBlock.Text(summaryReply)), "end_turn");
        }
        mainCalls++;
        lastMainRequest = request;
        return new AssistantTurn(List.of(new ContentBlock.Text(mainReply)), "end_turn");
    }
}