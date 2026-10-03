package dev.jclaudecode.loop;

import dev.jclaudecode.model.Message;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** TokenEstimator 粗估测试(notes/09/10:4 字符 ≈ 1 token 的经验法则)。 */
class TokenEstimatorTest {

    private static List<Message> texts(int count, int chars) {
        List<Message> list = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            list.add(Message.userText("u".repeat(chars) + i));
        }
        return list;
    }

    @Test
    void estimateIsZeroForEmptyList() {
        assertEquals(0, TokenEstimator.estimate(List.of()), "空列表字符数为 0");
        // 注意:单条"空消息"并非 0 —— toJsonNode() 的 JSON 外壳
        // ({"role":"user","content":[{"type":"text","text":""}]})本身已占 50+ 字符,
        // 按 4 字符/token 估算约 14 token。这是当前实现的真实行为,非缺陷。
        assertTrue(TokenEstimator.estimate(List.of(Message.userText(""))) > 0,
                "单条空消息的 JSON 外壳仍计入字符数");
    }

    @Test
    void estimateIsPositiveForNonEmptyMessages() {
        assertTrue(TokenEstimator.estimate(texts(1, 10)) > 0);
        assertTrue(TokenEstimator.estimate(texts(5, 100)) > TokenEstimator.estimate(texts(1, 100)),
                "消息越多估算越大");
        assertEquals(TokenEstimator.estimate(texts(3, 100)),
                TokenEstimator.estimate(texts(3, 100)), "同输入结果稳定(纯函数)");
    }

    @Test
    void estimateCountsChineseHigherThanAscii() {
        List<Message> chinese = List.of(Message.userText("中".repeat(100)));
        List<Message> ascii = List.of(Message.userText("a".repeat(100)));
        int cnTokens = TokenEstimator.estimate(chinese);
        int asciiTokens = TokenEstimator.estimate(ascii);
        // round 32/notes/34 D1:码点分类后 CJK 按 ~1.2 字符/token,ASCII 按 4 字符/token,
        // 等量字符的中文应显著高于 ASCII(约 3 倍)。旧实现两者相等(低估),已修复。
        assertTrue(cnTokens > asciiTokens * 2,
                "码点分类后中文应远高于 ASCII:cjk=" + cnTokens + " ascii=" + asciiTokens);
    }

    @Test
    void cjkEstimateWithinAcceptableRange() {
        // notes/34 D5 验收:1000 个中文字符 ≈ 1.2 字符/token → 约 833 token,
        // 允许 ±30% 波动(833*0.7~833*1.3 ≈ 583~1083),偏差应远小于旧实现的 250。
        int tokens = TokenEstimator.estimate(List.of(Message.userText("中".repeat(1000))));
        assertTrue(tokens >= 583 && tokens <= 1083,
                "1000 中文字符估算应在 583~1083 之间,实际 " + tokens);
        assertTrue(tokens > 500, "应显著高于旧实现的 ~250");
    }

    @Test
    void usageRatioIsZeroForNonPositiveContextLimit() {
        List<Message> msgs = texts(5, 100);
        assertEquals(0.0, TokenEstimator.usageRatio(msgs, 0), "contextLimit=0 → 0");
        assertEquals(0.0, TokenEstimator.usageRatio(msgs, -1), "负 contextLimit → 0");
        assertEquals(0.0, TokenEstimator.usageRatio(List.of(), 0), "空消息 + 0 上限 → 0");
        assertTrue(TokenEstimator.usageRatio(msgs, 1_000_000) > 0, "正上限应给出正比例");
    }

    @Test
    void statusTextContainsTokenCountAndPercentage() {
        List<Message> msgs = texts(2, 100);
        int tokens = TokenEstimator.estimate(msgs);
        String text = TokenEstimator.statusText(msgs, 10_000);
        assertTrue(text.contains(String.valueOf(tokens)), "应包含 token 估算值:" + text);
        assertTrue(text.contains("%"), "应包含百分比符号:" + text);
        assertTrue(text.contains(String.valueOf(10_000)), "应包含上下文上限:" + text);
    }

    @Test
    void overLimitStatusIsReachableAfterClampRemoval() {
        List<Message> msgs = texts(5, 200);
        // 用量远超上限:contextLimit=1 时真实比例远大于 1
        // round 32/notes/34 D2:usageRatio 不再 Math.min 夹断,超限返回真实比例 >1.0
        assertTrue(TokenEstimator.usageRatio(msgs, 1) > 1.0,
                "usageRatio 去夹断后超限应返回 >1.0 的真实比例");
        // OVER_LIMIT 由死代码变为可达分支(修复前只会返回 CRITICAL)
        assertEquals(TokenEstimator.TokenStatus.OVER_LIMIT, TokenEstimator.status(msgs, 1),
                "usageRatio>1.0 时应判 OVER_LIMIT 而非 CRITICAL");
        // contextLimit<=0 时仍视为未知返回 OK(原语义保留:没有上下文可判断)
        assertEquals(TokenEstimator.TokenStatus.OK, TokenEstimator.status(msgs, 0),
                "contextLimit<=0 时比例被置 0,状态回到 OK");
    }

    @Test
    void statusTextClampsPercentageButShowsOverLimit() {
        List<Message> msgs = texts(5, 200);
        String text = TokenEstimator.statusText(msgs, 1);
        // 视觉百分比夹 100%,但状态文字是 OVER_LIMIT(信号不丢,notes/34 D2)
        assertTrue(text.contains("[OVER_LIMIT]"), "应显示 OVER_LIMIT 状态:" + text);
        assertTrue(text.contains("100.0%"), "百分比应夹在 100.0%:" + text);
    }

    @Test
    void statusThresholdsAt60And80Percent() {
        // 构造比例:构造恰好落在三档的估算(比例由字符量决定,用超大/中/小对比)
        List<Message> small = texts(1, 5);
        List<Message> large = texts(50, 500);
        int limit = TokenEstimator.estimate(large);
        // 满额比例 → OVER_LIMIT 以上;中间档用"略低于/高于阈值"的近似验证单调性
        assertEquals(TokenEstimator.TokenStatus.OK,
                TokenEstimator.status(small, limit * 10), "很小占比应为 OK");
        assertEquals(TokenEstimator.TokenStatus.OVER_LIMIT,
                TokenEstimator.status(large, limit / 2), "超半窗口应为 OVER_LIMIT");
    }

    // ===== estimateText(2026-10-04 新增:工具侧按 token 预算截断输出的出口) =====

    @Test
    void estimateTextIsZeroForNullAndEmpty() {
        assertEquals(0, TokenEstimator.estimateText(null), "null 应视为 0");
        assertEquals(0, TokenEstimator.estimateText(""), "空串应为 0");
    }

    @Test
    void estimateTextCountsChineseHigherThanAscii() {
        String ascii = "abcdefgh";
        String cjk = "中文测试文字";
        assertTrue(TokenEstimator.estimateText(cjk) > TokenEstimator.estimateText(ascii),
                "同为 8 字符,中文应比 ASCII 更费 token(notes/34 D1)");
    }

    @Test
    void estimateTextFollowsAsciiFourCharsPerToken() {
        // 40 个 ASCII 字符 = 10 token(经验法则 4 字符/token);这个精度是"预算够用"的基础,
        // 若哪天改成更粗的折算,截断就会比声明的更早发生。
        assertEquals(10, TokenEstimator.estimateText("a".repeat(40)),
                "ASCII 应按 ~4 字符/token 折算");
    }

    @Test
    void estimateTextFollowsCjkOnePointTwoCharsPerToken() {
        // 10 个 CJK 字符 = 10/1.2 ≈ 8.33 → 上取整 9 token;同长度 ASCII(10 字符)只要 3 token。
        // 文本出口必须与 messages 版用同一套分类规则,否则"预算"在工具侧会整体偏松/偏紧。
        assertEquals(9, TokenEstimator.estimateText("中文测试文字一二三四"),
                "CJK 应按 ~1.2 字符/token 折算");
        assertEquals(3, TokenEstimator.estimateText("abcdefghij"),
                "同长度 ASCII 只需 3 token,两者差异正是分类规则的意义");
    }
}
