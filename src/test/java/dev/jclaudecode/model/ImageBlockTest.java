package dev.jclaudecode.model;

import dev.jclaudecode.session.Session;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 图片内容块(notes/385,阶段十一 G73)。
 *
 * <p>守护两件事:线格式必须是 Anthropic 的 image 块形态(既用于请求也用于落盘),
 * 以及会话 JSONL <b>往返后图片不丢</b>——丢了意味着 resume 之后模型看到一条
 * "文本还在但图没了"的消息,而这不会报任何错。
 */
class ImageBlockTest {

    @TempDir
    Path dir;

    @Test
    void jsonShapeFollowsAnthropicImageBlock() {
        var image = new ContentBlock.Image("image/png", "QUJD", "shot.png");

        var node = image.toJsonNode();

        assertEquals("image", node.path("type").asText());
        assertEquals("base64", node.path("source").path("type").asText());
        assertEquals("image/png", node.path("source").path("media_type").asText());
        assertEquals("QUJD", node.path("source").path("data").asText());
        assertEquals("shot.png", node.path("source_path").asText(), "来源路径用于展示/排障");
    }

    @Test
    void missingFieldsDegradeToEmptyInsteadOfNull() {
        // 缺 media_type / data 时序列化出空串而不是 JSON null:null 会让部分网关直接 400
        var node = new ContentBlock.Image(null, null, null).toJsonNode();

        assertEquals("", node.path("source").path("media_type").asText());
        assertEquals("", node.path("source").path("data").asText());
        assertTrue(node.path("source_path").isMissingNode(), "无来源就不写该字段");
    }

    @Test
    void sessionRoundTripKeepsImage() throws Exception {
        Session session = Session.open(dir.resolve("s.jsonl"));
        session.add(new Message(Role.USER, List.of(
                new ContentBlock.Text("看看这张图"),
                new ContentBlock.Image("image/jpeg", "Zm9v", "bug.jpg"))));

        Session resumed = Session.resume(session.transcriptFile());

        List<ContentBlock> blocks = resumed.messages().get(0).content();
        assertEquals(2, blocks.size(), "文本 + 图片两个块都要回来: " + blocks);
        assertTrue(blocks.get(0) instanceof ContentBlock.Text);
        ContentBlock.Image image = (ContentBlock.Image) blocks.get(1);
        assertEquals("image/jpeg", image.mediaType());
        assertEquals("Zm9v", image.base64Data());
        assertEquals("bug.jpg", image.sourcePath());
    }
}
