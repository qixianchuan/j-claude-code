package dev.jclaudecode.session;

import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 审查 §2.26(round 490):注入 system 的压缩摘要只能用最新一条。
 *
 * <p><b>要守的能力</b>:每次压缩都把上一次的摘要作为 prior summary 喂给总结模型,
 * 所以最新一条天然是累积结果。把全部记录拼起来既重复又自相矛盾,
 * 还会随压缩次数线性膨胀(每条上限 4k token),白白吃掉上下文预算。
 */
class SessionSystemSummaryTest {

    @TempDir
    Path dir;

    @Test
    void onlyLatestSummaryIsInjected() throws Exception {
        Session session = Session.open(dir.resolve("s.jsonl"));
        session.add(Message.userText("第一段"));
        session.compact(List.of(), "第一次摘要");
        session.add(Message.userText("第二段"));
        session.compact(List.of(), "第二次摘要");

        String summary = session.systemSummary();

        assertNotNull(summary);
        assertTrue(summary.contains("第二次摘要"), "应含最新摘要");
        assertFalse(summary.contains("第一次摘要"),
                "不应重复注入已被最新摘要吸收的旧摘要: " + summary);
    }

    @Test
    void allRecordsAreStillPersisted() throws Exception {
        // 转写文件是历史,仍然保留全部压缩记录;只有喂给模型的那一份取最新
        Session session = Session.open(dir.resolve("s.jsonl"));
        session.add(Message.userText("a"));
        session.compact(List.of(), "摘要一");
        session.compact(List.of(), "摘要二");

        Session resumed = Session.resume(dir.resolve("s.jsonl"));

        assertEquals(2, resumed.compactions().size(), "压缩记录应全部保留在转写里");
        assertTrue(resumed.systemSummary().contains("摘要二"));
        assertFalse(resumed.systemSummary().contains("摘要一"));
    }

    @Test
    void singleCompactionStillReportsOneOfOne() throws Exception {
        Session session = Session.open(dir.resolve("s.jsonl"));
        session.add(Message.userText("a"));
        session.compact(List.of(), "## Objective\n做一件事");

        String summary = session.systemSummary();

        assertTrue(summary.contains("早期上下文摘要 1/1"), summary);
        assertTrue(summary.contains("## Objective"), summary);
    }

    @Test
    void noCompactionMeansNoSummary() throws Exception {
        Session session = Session.open(dir.resolve("s.jsonl"));
        session.add(Message.userText("a"));
        assertEquals(null, session.systemSummary());
    }
}
