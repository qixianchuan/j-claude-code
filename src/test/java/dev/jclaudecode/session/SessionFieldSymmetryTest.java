package dev.jclaudecode.session;

import dev.jclaudecode.model.ContentBlock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 会话读写的**字段级**对称性（R544 批次 D 的 P2-6 / P2-7）。
 *
 * <p>R543 之后"每种块类型都能读回"已达成（类型级 6/6），本类钉的是最后一类不对称：
 * 字段缺失时的默认值处理。两条用例都在"写→读→再写"的链路上，缺陷存在时必红。
 */
class SessionFieldSymmetryTest {

    private static Path writeTranscript(Path dir, String... lines) throws Exception {
        Path tf = dir.resolve("s.jsonl");
        Files.createDirectories(tf.getParent());
        Files.writeString(tf, String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
        return tf;
    }

    @Test
    void toolUseWithoutInputFieldNeverRoundTripsToJsonNull(@TempDir Path dir) throws Exception {
        // R544(P2-6)：`block.path("input")` 在**字段缺失**时返回 MissingNode（既不 null 也不 isNull），
        // 而 withInput 的旧守卫只判 null/isNull → MissingNode 原样进 record，回写时产出
        // `"input":null` —— 正是该方法 javadoc 声明要防的形态（"部分模型/网关会拒绝非对象的 input"）。
        // 实测后果：--resume 一条命中过无参工具的老会话 → 第二轮请求被严格网关 400（不重试）→ 会话不可用。
        Path tf = writeTranscript(dir, "{\"role\":\"assistant\",\"content\":[{\"type\":\"tool_use\","
                + "\"id\":\"tu_1\",\"name\":\"Bash\"}]}");
        Session s = Session.resume(tf);
        ContentBlock.ToolUse use = (ContentBlock.ToolUse) s.messages().get(0).content().get(0);
        assertTrue(use.input().isObject(), "缺失 input 必须规约成空对象，实际: " + use.input());
        assertTrue(use.toJsonNode().get("input").isObject(),
                "回写不得产出 \"input\":null，实际: " + use.toJsonNode());
    }

    @Test
    void stringContentLineIsReadBackAsTextBlock(@TempDir Path dir) throws Exception {
        // R544(P2-7)：`{"role":"user","content":"纯文本"}` 是 Anthropic 合法形态（也是别的工具链产出的
        // 常见形态）。旧 parseMessage 只处理 isArray → 这种行读成 0 块，再由 AgentLoop.normalizeMessages
        // 整条丢弃：用户"恢复的会话少了几轮"且**无任何告警**；而同文件 firstUserSnippet 明确声称兼容
        // 该形态 —— 同一个类里两个函数对线格式口径自相矛盾。
        Path tf = writeTranscript(dir, "{\"role\":\"user\",\"content\":\"纯文本历史\"}");
        Session s = Session.resume(tf);
        assertEquals(1, s.messages().size());
        List<ContentBlock> blocks = s.messages().get(0).content();
        assertEquals(1, blocks.size(), "字符串 content 必须读回成一个 Text 块，而不是 0 块后被整条丢弃");
        assertTrue(blocks.get(0).toString().contains("纯文本历史"),
                "文本内容不得丢失: " + blocks.get(0));
    }
}
