package dev.jclaudecode.loop;

import dev.jclaudecode.TestProvider;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;
import dev.jclaudecode.model.Role;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.tool.PermissionGate;
import dev.jclaudecode.tool.ToolRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 图片附件进入循环(notes/385,阶段十一 G73)。
 *
 * <p>这里守护的是"图片真的随请求发出去了"与"图片没有把 token 预算算爆"两条——
 * 前者靠断言模型请求里能看到 image 块,后者靠断言一张大图的折算成本与它的
 * base64 长度<b>无关</b>(若按字符折算,一张 1MB 截图会算出几十万 token,
 * 上下文预算当场爆掉,触发毫无必要的压缩)。
 */
class ImageAttachmentTest {

    @TempDir
    Path dir;

    @Test
    void imageReachesTheModelRequest() throws Exception {
        TestProvider provider = new TestProvider(false);
        // 注册一个工具:TestProvider 以「tools 为空」判定这是总结调用而非主请求,
        // 空注册表会把主请求记成 summaryCalls,lastMainRequest 就永远是 null
        ToolRegistry tools = new ToolRegistry();
        tools.register(new dev.jclaudecode.tool.ReadTool());
        Session session = Session.open(dir.resolve("s.jsonl"));
        AgentLoop loop = new AgentLoop(provider, tools, PermissionGate.defaults(),
                Approver.alwaysAllow(), session, dir, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS);

        var image = new ContentBlock.Image("image/png", "QUJD", "shot.png");
        loop.runOnce("看看这张图", List.of(image), null);

        List<ContentBlock> content = provider.lastMainRequest.messages().stream()
                .filter(m -> m.role() == Role.USER)
                .flatMap(m -> m.content().stream())
                .toList();
        assertTrue(content.stream().anyMatch(b -> b instanceof ContentBlock.Text t
                && t.text().equals("看看这张图")), "文本要在: " + content);
        assertSame(image, content.stream().filter(b -> b instanceof ContentBlock.Image).findFirst()
                .orElse(null), "图片块要原样进入请求");
    }

    @Test
    void emptyAttachmentsKeepThePlainUserMessage() throws Exception {
        TestProvider provider = new TestProvider(false);
        Session session = Session.open(dir.resolve("s2.jsonl"));
        ToolRegistry tools2 = new ToolRegistry();
        tools2.register(new dev.jclaudecode.tool.ReadTool());
        AgentLoop loop = new AgentLoop(provider, tools2, PermissionGate.defaults(),
                Approver.alwaysAllow(), session, dir, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS);

        loop.runOnce("纯文本", List.of(), null);

        Message user = provider.lastMainRequest.messages().stream()
                .filter(m -> m.role() == Role.USER).findFirst().orElseThrow();
        assertEquals(1, user.content().size(), "无附件时保持单文本块(与旧行为逐字一致)");
    }

    @Test
    void estimatorCountsImageAsFixedCostNotBase64Length() {
        String bigBase64 = "A".repeat(1_400_000); // 约 1MB 截图的 base64 规模
        Message withImage = new Message(Role.USER, List.of(
                new ContentBlock.Text("看图"),
                new ContentBlock.Image("image/png", bigBase64, "big.png")));

        int tokens = TokenEstimator.estimate(List.of(withImage));

        assertTrue(tokens < 5_000, "图片按固定成本折算,不应随 base64 长度增长,实测 " + tokens);
        assertTrue(tokens >= TokenEstimator.IMAGE_TOKEN_COST,
                "至少要算上一张图的固定成本,实测 " + tokens);
    }

    @Test
    void estimatorWithoutImageUnchanged() {
        // 反向断言:没有图片时,折算路径与旧版完全相同(不带任何图片开销)
        Message textOnly = Message.userText("普通消息");

        int tokens = TokenEstimator.estimate(List.of(textOnly));

        assertEquals(TokenEstimator.estimateMessage(textOnly), tokens, "单条估算与列表估算同源");
        assertTrue(tokens < 100, "纯文本不应被算上图片成本,实测 " + tokens);
    }
}
