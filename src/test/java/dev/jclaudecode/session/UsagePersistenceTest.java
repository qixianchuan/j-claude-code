package dev.jclaudecode.session;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 用量持久化守卫测试（spike · workbuddy T1-23 借鉴）。
 *
 * <p>四条断言直接对应卡片的四个验收问题：① 反推性（聚合能否精确分解回每一轮）
 * ② 可重建性（删掉派生文件后能否得到完全一致的结果）③ 压缩存活性（压缩后最早一轮是否还在）
 * ④ 分列正确性（实测与估算是否始终分列且总数 = 两者之和）。另加"跨进程（resume）后仍一致"。</p>
 *
 * <p>被守护的不变量是这条：<b>逐调用原始记录是源，聚合永远是派生</b> ——
 * 一旦有人为了"只存一个总数"而砍掉原始行，本测试的 ① 会立刻变红。</p>
 */
class UsagePersistenceTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 一个固定的"某天中午"时间戳（用系统时区换算成日期，避免测试与实现口径不一致）。 */
    private static final long DAY1 = Instant.parse("2026-10-16T12:00:00Z").toEpochMilli();
    private static final long DAY2 = DAY1 + 24L * 60 * 60 * 1000;

    @TempDir
    Path dir;

    private static UsageRecord measured(long in, long out, long ts) {
        return new UsageRecord(true, in, out, -1, -1, "anthropic", "claude-x", ts);
    }

    private static UsageRecord estimated(long in, long out, long ts) {
        return new UsageRecord(false, in, out, -1, -1, "anthropic", "claude-x", ts);
    }

    private static String dayKey(long ts) {
        return Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault()).toLocalDate().toString();
    }

    private static long sum(JsonNode bucket, String source, String field) {
        return bucket.path(source).path(field).asLong();
    }

    // ---------------------------------------------------------------- 验收 4：分列

    /** 实测与估算必须分列累计，且各自轮数正确；总数 = 两者之和。 */
    @Test
    void measuredAndEstimatedStaySeparate() throws Exception {
        Session s = Session.open(dir.resolve("s.jsonl"));
        s.addUsage(measured(100, 10, DAY1));
        s.addUsage(measured(200, 20, DAY1));
        s.addUsage(estimated(300, 30, DAY1));

        JsonNode totals = totalsOf(s);
        assertEquals(2, sum(totals, UsageRecord.SOURCE_MEASURED, "turns"));
        assertEquals(1, sum(totals, UsageRecord.SOURCE_ESTIMATED, "turns"));
        assertEquals(300, sum(totals, UsageRecord.SOURCE_MEASURED, "input"));
        assertEquals(300, sum(totals, UsageRecord.SOURCE_ESTIMATED, "input"));
        // 总数 = 两者之和（而不是混算成一个数）
        assertEquals(600, sum(totals, UsageRecord.SOURCE_MEASURED, "input")
                + sum(totals, UsageRecord.SOURCE_ESTIMATED, "input"));
    }

    // ---------------------------------------------------------------- 验收 1：反推性

    /**
     * 反推性：给定"某天的聚合 token 数"，能否精确反推构成该天的每一轮调用明细？
     *
     * <p>这是 WorkBuddy 做不到的那一条（它 db 侧只留按对话请求折叠后的聚合值，
     * 单条量与总量都差约 10 倍且无法回溯）。本测试的做法是：拿聚合出来的某天数字，
     * 与"原始记录里属于该天的记录之和"逐项对齐 —— 能对齐即原始粒度未丢。</p>
     */
    @Test
    void aggregateCanBeTracedBackToEachTurn() throws Exception {
        Session s = Session.open(dir.resolve("s.jsonl"));
        // 第一天 3 轮、第二天 2 轮，且实测/估算混排
        s.addUsage(measured(11, 1, DAY1));
        s.addUsage(estimated(22, 2, DAY1));
        s.addUsage(measured(33, 3, DAY1));
        s.addUsage(measured(44, 4, DAY2));
        s.addUsage(estimated(55, 5, DAY2));

        JsonNode view = UsageLedger.derive(s.usages(), s.transcriptFile(), 1L);
        JsonNode byDay = view.path("byDay");

        // 从原始记录独立重算"每一天应当是多少"，再与派生视图对账
        for (String day : List.of(dayKey(DAY1), dayKey(DAY2))) {
            long expMeasuredIn = 0;
            long expEstimatedIn = 0;
            int expMeasuredTurns = 0;
            for (UsageRecord r : s.usages()) {
                if (!dayKey(r.epochMillis()).equals(day)) {
                    continue;
                }
                if (r.measured()) {
                    expMeasuredIn += r.inputTokens();
                    expMeasuredTurns++;
                } else {
                    expEstimatedIn += r.inputTokens();
                }
            }
            JsonNode bucket = byDay.path(day);
            assertEquals(expMeasuredIn, sum(bucket, UsageRecord.SOURCE_MEASURED, "input"),
                    "第 " + day + " 天的实测输入必须能由原始逐轮记录精确重算");
            assertEquals(expEstimatedIn, sum(bucket, UsageRecord.SOURCE_ESTIMATED, "input"),
                    "第 " + day + " 天的估算输入必须能由原始逐轮记录精确重算");
            assertEquals(expMeasuredTurns, sum(bucket, UsageRecord.SOURCE_MEASURED, "turns"));
        }

        // 逐轮明细本身必须还在（这是"能反推"的前提，不是结果）
        assertEquals(5, s.usages().size(), "原始逐轮记录不得被聚合取代");
        assertEquals(11, s.usages().get(0).inputTokens(), "最早一轮仍可逐条读出");
    }

    // ---------------------------------------------------------------- 验收 2：可重建性

    /** 删除派生文件后 rebuild，结果必须与删除前**完全一致**（含头部之外的每个数字）。 */
    @Test
    void rebuildAfterDeleteYieldsIdenticalView() throws Exception {
        Session s = Session.open(dir.resolve("s.jsonl"));
        s.addUsage(measured(100, 10, DAY1));
        s.addUsage(estimated(200, 20, DAY2));

        Path usageRoot = dir.resolve("usage");
        Path file = UsageLedger.rebuild(s, dir.resolve("proj"), usageRoot, 12345L);
        String first = MAPPER.readTree(Files.readString(file)).path("totals").toString();

        assertTrue(Files.deleteIfExists(file), "前置：派生文件应已生成并可删除");
        Path again = UsageLedger.rebuild(s, dir.resolve("proj"), usageRoot, 12345L);
        String second = MAPPER.readTree(Files.readString(again)).path("totals").toString();

        assertEquals(first, second, "删除后重建必须逐字段一致（聚合未丢粒度）");
    }

    /** 头部自描述：必须指回源转写、标明口径版本 —— 否则读方无法判断缓存能否复用。 */
    @Test
    void headerIsSelfDescribing() throws Exception {
        Session s = Session.open(dir.resolve("s.jsonl"));
        s.addUsage(measured(1, 1, DAY1));
        Path file = UsageLedger.rebuild(s, dir.resolve("proj"), dir.resolve("usage"), 999L);

        JsonNode view = MAPPER.readTree(Files.readString(file));
        assertEquals(UsageLedger.SCHEMA_VERSION, view.path("schemaVersion").asInt());
        assertEquals(UsageLedger.ALGO, view.path("algo").asText());
        assertEquals(999L, view.path("derivedAt").asLong());
        assertEquals(s.transcriptFile().toString(), view.path("derivedFrom").asText(),
                "derivedFrom 必须指回源转写");
        assertEquals(1, view.path("sourceRecords").asInt());
    }

    /** 缓存新鲜度：源转写更新后派生视图应被判为过期（不因"文件已存在"而跳过校验）。 */
    @Test
    void staleIsDetectedWhenSourceIsNewer() throws Exception {
        Path transcript = dir.resolve("s.jsonl");
        Session s = Session.open(transcript);
        s.addUsage(measured(1, 1, DAY1));
        Path file = UsageLedger.rebuild(s, dir.resolve("proj"), dir.resolve("usage"),
                System.currentTimeMillis());
        JsonNode view = MAPPER.readTree(Files.readString(file));

        assertFalse(UsageLedger.stale(view, dir.resolve("proj")), "刚重建的应视为新鲜");

        // 源转写被更新（模拟"又跑了一轮"）→ 派生视图必须被判为过期，而不是照旧返回缓存
        Files.setLastModifiedTime(transcript,
                java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 60_000));
        assertTrue(UsageLedger.stale(view, dir.resolve("proj")), "源比缓存新时必须判过期");

        // 口径不符也必须判过期（不按旧口径静默解读）
        ((com.fasterxml.jackson.databind.node.ObjectNode) view).put("algo", "usage-rows/v0");
        assertTrue(UsageLedger.stale(view, dir.resolve("proj")), "口径不符必须判过期");
    }

    // ---------------------------------------------------------------- 验收 3：压缩存活性

    /** 压缩会重写整个转写文件 —— 用量行必须活着（这是本机制最容易被漏掉的一环）。 */
    @Test
    void usageRowsSurviveCompaction() throws Exception {
        Path transcript = dir.resolve("s.jsonl");
        Session s = Session.open(transcript);
        s.add(Message.userText("第一轮"));
        s.addUsage(measured(11, 1, DAY1));
        s.add(Message.userText("第二轮"));
        s.addUsage(measured(22, 2, DAY1));
        JsonNode before = UsageLedger.derive(s.usages(), transcript, 0L).path("totals");

        // 压缩：只保留最后一条消息，历史消息行在磁盘上永久丢失
        s.compact(List.of(Message.userText("保留")), "摘要");

        assertEquals(2, s.usages().size(), "压缩后原始用量记录不得减少");
        assertEquals(2, countUsageLines(transcript), "压缩后磁盘上必须仍有 2 行 usage");
        assertEquals(before.toString(),
                UsageLedger.derive(s.usages(), transcript, 0L).path("totals").toString(),
                "压缩前后派生数字必须一致（否则就是丢了粒度）");
        assertEquals(1, s.messages().size(), "前置对照：消息确实被压缩掉了");
    }

    /** 会话回退同样会重写转写文件 —— 用量行同样必须活着。 */
    @Test
    void usageRowsSurviveRewind() throws Exception {
        Path transcript = dir.resolve("s.jsonl");
        Session s = Session.open(transcript);
        s.add(Message.userText("第一轮"));
        s.addUsage(measured(11, 1, DAY1));
        s.add(Message.userText("第二轮"));
        s.addUsage(measured(22, 2, DAY2));

        s.rewindTurns(1);

        assertEquals(2, s.usages().size(), "回退不得丢用量记录（账不是上下文）");
        assertEquals(2, countUsageLines(transcript));
    }

    /** /clear 的语义是"清上下文"，不是"清账"：消息清空、用量行保留（本 spike 的有意例外）。 */
    @Test
    void clearDropsMessagesButKeepsUsageRows() throws Exception {
        Path transcript = dir.resolve("s.jsonl");
        Session s = Session.open(transcript);
        s.add(Message.userText("第一轮"));
        s.addUsage(measured(11, 1, DAY1));

        s.reset();

        assertTrue(s.messages().isEmpty(), "reset 后消息应为空");
        assertEquals(1, s.usages().size(), "reset 后用量记录必须保留");
        assertEquals(1, countUsageLines(transcript), "磁盘上 usage 行必须保留");
    }

    /** 压缩重建必须按原时序保留 usage 与保留消息的相对位置，而不是把所有 usage 堆到最前。 */
    @Test
    void compactKeepsUsageInterleavedWithPreservedMessages() throws Exception {
        Path transcript = dir.resolve("s.jsonl");
        Session s = Session.open(transcript);
        Message u1 = Message.userText("第一轮");
        Message a1 = Message.assistant(List.of(new ContentBlock.Text("回答一")));
        Message u2 = Message.userText("第二轮");
        s.add(u1);
        s.addUsage(measured(11, 1, DAY1));
        s.add(a1);
        s.addUsage(measured(22, 2, DAY1));
        s.add(u2);
        s.addUsage(measured(33, 3, DAY2));

        s.compact(List.of(u2), "摘要");

        List<String> lines = Files.readAllLines(transcript);
        int compaction = indexOfLine(lines, "\"type\":\"compaction\"");
        int usage1 = indexOfLine(lines, "\"input\":11");
        int usage2 = indexOfLine(lines, "\"input\":22");
        int msgU2 = indexOfLine(lines, "第二轮");
        int usage3 = indexOfLine(lines, "\"input\":33");
        assertTrue(compaction >= 0 && usage1 > compaction && usage1 < usage2
                        && usage2 < msgU2 && msgU2 < usage3,
                "usage 行应按原时序交织在保留消息前后，实际: " + lines);
        assertEquals(1, s.messages().size());
        assertEquals(3, s.usages().size());
    }

    /** 手工/未来压缩器传入非同一对象 preserved 时走尾段启发式；连续两次 compact 不丢、不乱序。 */
    @Test
    void nonIdentityPreservedListMapsByTailAcrossRepeatedCompacts() throws Exception {
        Session s = Session.open(dir.resolve("s.jsonl"));
        s.add(Message.userText("一"));
        s.addUsage(measured(11, 1, DAY1));
        s.add(Message.userText("二"));
        s.addUsage(measured(22, 2, DAY1));
        s.add(Message.userText("三"));
        s.addUsage(measured(33, 3, DAY2));

        s.compact(List.of(Message.userText("保留一")), "摘要一");
        s.compact(List.of(Message.userText("保留二")), "摘要二");

        List<String> lines = Files.readAllLines(s.transcriptFile());
        assertEquals(3, s.usages().size(), "多次压缩不得丢 usage");
        int c1 = indexOfLine(lines, "摘要一");
        int c2 = indexOfLine(lines, "摘要二");
        int usage11 = indexOfLine(lines, "\"input\":11");
        int usage22 = indexOfLine(lines, "\"input\":22");
        int msg = indexOfLine(lines, "保留二");
        int usage33 = indexOfLine(lines, "\"input\":33");
        assertTrue(c1 >= 0 && c2 > c1 && usage11 > c2 && usage11 < usage22
                        && usage22 < msg && msg < usage33,
                "两次非 identity compact 后 usage 应仍在保留消息前后保持原序，实际: " + lines);
        assertEquals(-1, indexOfLine(lines, "保留一"), "前一次保留消息应被第二次压缩替换");
    }

    /** 旧版本把 usage 行放在文件头部的转写，resume 后 compact/rewind 仍保序且不丢用量。 */
    @Test
    void resumeLegacyHeaderUsageSurvivesCompactAndRewind() throws Exception {
        Path file = dir.resolve("legacy.jsonl");
        Session s = Session.open(file);
        s.add(Message.userText("旧问"));
        s.addUsage(measured(7, 1, DAY1));
        s.add(Message.assistant(List.of(new ContentBlock.Text("旧答"))));
        s.addUsage(measured(8, 2, DAY1));

        List<String> original = Files.readAllLines(file);
        List<String> legacy = new ArrayList<>();
        legacy.add(original.get(0)); // session_meta 头
        for (int i = 1; i < original.size(); i++) {
            if (original.get(i).contains("\"type\":\"usage\"")) {
                legacy.add(original.get(i));
            }
        }
        for (int i = 1; i < original.size(); i++) {
            if (!original.get(i).contains("\"type\":\"usage\"")) {
                legacy.add(original.get(i));
            }
        }
        Files.write(file, legacy, StandardCharsets.UTF_8);

        Session resumed = Session.resume(file);
        assertEquals(2, resumed.messages().size());
        assertEquals(2, resumed.usages().size());
        resumed.compact(List.of(resumed.messages().get(1)), "旧转写摘要");
        List<String> rebuilt = Files.readAllLines(file);
        int comp = indexOfLine(rebuilt, "旧转写摘要");
        int usage7 = indexOfLine(rebuilt, "\"input\":7");
        int usage8 = indexOfLine(rebuilt, "\"input\":8");
        int answer = indexOfLine(rebuilt, "旧答");
        assertTrue(comp >= 0 && usage7 > comp && usage7 < usage8 && usage8 < answer,
                "旧转写头部 usage 压缩后应仍在保留消息之前，实际: " + rebuilt);

        resumed.rewindTurns(1);
        List<String> afterRewind = Files.readAllLines(file);
        assertEquals(2, resumed.usages().size());
        assertTrue(indexOfLine(afterRewind, "\"input\":7") >= 0
                        && indexOfLine(afterRewind, "\"input\":8") >= 0,
                "rewind 清掉消息后 usage 行仍应保留: " + afterRewind);
        assertTrue(afterRewind.stream().noneMatch(l -> l.contains("旧答")),
                "rewind 后保留消息应被移除");
    }

    /** 相对 derivedFrom 应按 cwd 解析并与当前会话源匹配。 */
    @Test
    void staleResolvesRelativeDerivedFromAgainstCwd() throws Exception {
        Path proj = dir.resolve("proj");
        Files.createDirectories(proj);
        Session s = Session.open(proj.resolve("s.jsonl"));
        s.addUsage(measured(1, 1, DAY1));
        long now = System.currentTimeMillis() + 1000;
        Path file = UsageLedger.rebuild(s, proj, dir.resolve("usage"), now);
        ObjectNode view = (ObjectNode) UsageLedger.loadFile(file).deepCopy();
        view.put("derivedFrom", Path.of("s.jsonl").toString());

        assertFalse(UsageLedger.stale(view, proj, s.transcriptFile()),
                "相对 derivedFrom 应基于 cwd 解析并匹配当前会话");
        assertTrue(UsageLedger.stale(view, dir.resolve("other"), s.transcriptFile()),
                "基于其它 cwd 解析不到源文件/不匹配当前会话时应判过期");
    }

    /** Windows 大小写不敏感路径下，仅大小写不同的 derivedFrom 仍视为当前会话源。 */
    @Test
    void staleTreatsCaseVariantsAsSameSourceOnWindows() throws Exception {
        Assumptions.assumeTrue(
                System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win"),
                "仅 Windows 路径大小写不敏感");
        Path proj = dir.resolve("proj");
        Files.createDirectories(proj);
        Session s = Session.open(proj.resolve("MixedCase.jsonl"));
        s.addUsage(estimated(1, 1, DAY1));
        long now = System.currentTimeMillis() + 1000;
        Path file = UsageLedger.rebuild(s, proj, dir.resolve("usage"), now);
        ObjectNode view = (ObjectNode) UsageLedger.loadFile(file).deepCopy();
        view.put("derivedFrom", s.transcriptFile().toString().toUpperCase(Locale.ROOT));

        assertFalse(UsageLedger.stale(view, proj, s.transcriptFile()),
                "Windows 下仅大小写不同的同一路径应视为当前会话");
    }

    /** 转写前部有很多 usage 行时，/sessions 的首条用户摘要不能因前 60 行被占满而退化。 */
    @Test
    void summarySnippetSkipsManyLeadingUsageRows() throws Exception {
        Path transcript = dir.resolve("s.jsonl");
        Session s = Session.open(transcript);
        for (int i = 0; i < 65; i++) {
            s.addUsage(measured(1, 1, DAY1 + i));
        }
        s.add(Message.userText("首条用户消息仍然可见"));

        String line = Session.summaryLine(transcript);

        assertTrue(line.contains("首条用户消息仍然可见"),
                "前 60 行被 usage 占满时摘要不应退化成无备注: " + line);
    }

    /** 派生视图按会话隔离；跨会话视图不得因 mtime 较旧而被误判为当前会话的新鲜缓存。 */
    @Test
    void derivedViewsAreIsolatedPerSessionAndRejectForeignSource() throws Exception {
        Session a = Session.open(dir.resolve("a.jsonl"));
        a.addUsage(measured(100, 10, DAY1));
        Session b = Session.open(dir.resolve("b.jsonl"));
        b.addUsage(estimated(200, 20, DAY1));
        Path proj = dir.resolve("proj");
        Path root = dir.resolve("usage");
        long now = System.currentTimeMillis() + 1000;

        Path fa = UsageLedger.rebuild(a, proj, root, now);
        Path fb = UsageLedger.rebuild(b, proj, root, now);

        assertNotEquals(fa, fb, "同项目不同会话必须落不同派生文件");
        assertEquals(Session.projectKey(proj), fa.getParent().getFileName().toString());
        assertEquals("a.json", fa.getFileName().toString());
        assertEquals("b.json", fb.getFileName().toString());
        JsonNode va = UsageLedger.loadFile(fa);
        JsonNode vb = UsageLedger.loadFile(fb);
        assertFalse(UsageLedger.stale(va, proj, a.transcriptFile()), "A 自己的视图应判新鲜");
        assertTrue(UsageLedger.stale(va, proj, b.transcriptFile()), "A 的视图不能当作 B 的新鲜缓存");
        assertEquals(100, sum(va.path("totals"), UsageRecord.SOURCE_MEASURED, "input"));
        assertEquals(200, sum(vb.path("totals"), UsageRecord.SOURCE_ESTIMATED, "input"));
    }

    /** 未知 token(-1) 只累计 unknown 次数，不得并入已知合计冒充 0。 */
    @Test
    void unknownTokenFieldsAreCountedNotFoldedIntoKnownSums() throws Exception {
        Session s = Session.open(dir.resolve("s.jsonl"));
        s.addUsage(new UsageRecord(true, 10, 2, -1, -1, "p", "m", DAY1));
        s.addUsage(new UsageRecord(true, 5, 1, 3, -1, "p", "m", DAY1));

        JsonNode m = UsageLedger.derive(s.usages(), s.transcriptFile(), 1L)
                .path("totals").path(UsageRecord.SOURCE_MEASURED);

        assertEquals(2, m.path("turns").asLong());
        assertEquals(15, m.path("input").asLong());
        assertEquals(3, m.path("output").asLong());
        assertEquals(3, m.path("cacheRead").asLong(), "只有已知值参与合计");
        assertEquals(1, m.path("unknownCacheRead").asLong());
        assertEquals(2, m.path("unknownCacheCreation").asLong());
        assertEquals(0, m.path("unknownInput").asLong());
    }

    // ---------------------------------------------------------------- 跨进程一致性

    /** 进程重启（resume）后：原始行能读回、派生视图仍能算出同一结果。 */
    @Test
    void resumeRestoresUsageRowsAndRebuildStaysConsistent() throws Exception {
        Path transcript = dir.resolve("s.jsonl");
        Session s = Session.open(transcript);
        s.add(Message.userText("第一轮"));
        s.addUsage(measured(100, 10, DAY1));
        s.addUsage(estimated(200, 20, DAY1));
        Path usageRoot = dir.resolve("usage");
        Path file = UsageLedger.rebuild(s, dir.resolve("proj"), usageRoot, 1L);
        String before = MAPPER.readTree(Files.readString(file)).path("totals").toString();

        // 模拟进程重启：换一个全新 Session 对象从磁盘恢复
        Session resumed = Session.resume(transcript);
        assertNotSame(s, resumed);
        assertEquals(2, resumed.usages().size(), "resume 必须把 usage 行解析回内存列表");
        assertEquals(100, resumed.usages().get(0).inputTokens());
        assertEquals(UsageRecord.SOURCE_MEASURED, resumed.usages().get(0).source());
        assertEquals(UsageRecord.SOURCE_ESTIMATED, resumed.usages().get(1).source());
        assertNotNull(resumed.usages().get(0).providerId(), "provider 应随行恢复");

        Path again = UsageLedger.rebuild(resumed, dir.resolve("proj"), usageRoot, 2L);
        assertEquals(before, MAPPER.readTree(Files.readString(again)).path("totals").toString(),
                "重启后重建的数字必须与重启前一致");
    }

    /** 未知字段/缺失字段的行不应让 resume 崩（转写可能来自更早的版本）。 */
    @Test
    void resumeToleratesPartialUsageLine() throws Exception {
        Path transcript = dir.resolve("s.jsonl");
        Files.writeString(transcript, """
                {"type":"usage","source":"measured","input":7,"ts":1}
                """);
        Session resumed = Session.resume(transcript);
        assertEquals(1, resumed.usages().size());
        assertEquals(7, resumed.usages().get(0).inputTokens());
        assertEquals(-1, resumed.usages().get(0).outputTokens(), "缺失字段按未知(-1)处理，不冒充当 0");
        assertEquals(-1, resumed.usages().get(0).cacheReadTokens());
    }

    /** 缺失 source 字段时不能冒充"供应商实测"，按估算记录处理。 */
    @Test
    void missingSourceDefaultsToEstimatedNotMeasured() throws Exception {
        Path transcript = dir.resolve("s.jsonl");
        Files.writeString(transcript, "{\"type\":\"usage\",\"input\":5,\"ts\":1}\n");
        Session resumed = Session.resume(transcript);
        assertEquals(1, resumed.usages().size());
        assertFalse(resumed.usages().get(0).measured(), "缺 source 不得默认视为实测");
        assertEquals(UsageRecord.SOURCE_ESTIMATED, resumed.usages().get(0).source());
    }

    /** 派生视图头部损坏/源缺失/非法路径时按"需重建"处理，不抛异常也不声称新鲜。 */
    @Test
    void staleTreatsUnusableSourceHintAsStale() throws Exception {
        Session s = Session.open(dir.resolve("s.jsonl"));
        s.addUsage(measured(1, 1, DAY1));
        com.fasterxml.jackson.databind.node.ObjectNode view =
                UsageLedger.derive(s.usages(), s.transcriptFile(), 1L);
        view.put("derivedFrom", "bad" + (char) 0 + "path");
        assertTrue(UsageLedger.stale(view, dir), "非法 derivedFrom 应判过期");
        view.put("derivedFrom", dir.resolve("missing.jsonl").toString());
        assertTrue(UsageLedger.stale(view, dir), "源文件缺失应判过期");
        view.put("derivedFrom", "   ");
        assertTrue(UsageLedger.stale(view, dir), "空 derivedFrom 应判过期");
    }

    /** sessionId 净化后附加短哈希：非法字符不同的原始 id 不得撞到同一派生文件，也不得逃出项目目录。 */
    @Test
    void sanitizedSessionIdsGetStableCollisionResistantNames() {
        Path proj = dir.resolve("proj");
        Path root = dir.resolve("usage");
        Path slash = UsageLedger.fileFor(proj, root, "a/b");
        Path underscore = UsageLedger.fileFor(proj, root, "a_b");

        assertNotEquals(slash, underscore, "a/b 与 a_b 必须落到不同派生文件");
        assertEquals(slash, UsageLedger.fileFor(proj, root, "a/b"), "同一 id 多次调用必须稳定");
        assertTrue(slash.getFileName().toString().matches("a_b-[0-9a-f]{8}\\.json"), slash.toString());
        assertEquals(Session.projectKey(proj), slash.getParent().getFileName().toString());
        Path dots = UsageLedger.fileFor(proj, root, "..");
        assertEquals(slash.getParent(), dots.getParent(), "净化后不得逃出项目目录");
        assertTrue(dots.getFileName().toString().matches("_-[0-9a-f]{8}\\.json"), dots.toString());
        assertEquals("plain.json", UsageLedger.fileFor(proj, root, "plain").getFileName().toString(),
                "正常 sessionId 保持原名，兼容既有文件");
        String boundary = "n".repeat(64);
        assertEquals(boundary + ".json", UsageLedger.fileFor(proj, root, boundary).getFileName().toString(),
                "64 字符普通 id 不进入哈希分支；62 字符上界只约束哈希后的文件名");
    }

    /** 超长 id 仍须生成可实际写盘的有界文件名，且不同 id 不得因截前缀碰撞。 */
    @Test
    void overlongSessionIdsGetWritableBoundedHashedNames() throws IOException {
        Path proj = dir.resolve("proj");
        Path root = dir.resolve("usage");
        String first = "s".repeat(300) + "-first";
        String second = "s".repeat(300) + "-second";
        Path file = UsageLedger.fileFor(proj, root, first);

        assertTrue(file.getFileName().toString().length() <= 62,
                "哈希分支的派生文件单组件必须有界，实际: " + file.getFileName());
        assertNotEquals(file, UsageLedger.fileFor(proj, root, second),
                "相同超长前缀的不同 id 不得撞到同一文件");
        Path rebuilt = UsageLedger.rebuild(Session.open(proj.resolve(first + ".jsonl")), proj, root, 1L);
        assertEquals(file, rebuilt);
        assertTrue(Files.isRegularFile(rebuilt), "有界派生文件名必须能实际落盘");
    }

    /** Windows 设备名不能原样用作派生文件名；统一哈希命名才可写且跨平台稳定。 */
    @Test
    void windowsReservedSessionIdsGetWritableHashedNames() throws IOException {
        Path proj = dir.resolve("proj");
        Path root = dir.resolve("usage");
        Path file = UsageLedger.fileFor(proj, root, "CON");
        assertNotEquals("CON.json", file.getFileName().toString(),
                "Windows 设备名不得原样进入派生文件名");
        assertNotEquals(file, UsageLedger.fileFor(proj, root, "NUL"),
                "不同设备名仍须映射到不同派生文件");
        for (String reserved : List.of("con", "PRN", "COM1.foo", "LPT9")) {
            assertNotEquals(reserved + ".json", UsageLedger.fileFor(proj, root, reserved).getFileName().toString(),
                    "大小写、COM/LPT 数字和扩展名边界不得原样落名: " + reserved);
        }

        Path rebuilt = UsageLedger.rebuild(Session.open(proj.resolve("CON.jsonl")), proj, root, 1L);
        assertEquals(file, rebuilt);
        assertTrue(Files.isRegularFile(rebuilt), "设备名会话的派生文件必须能实际落盘");
    }

    /** 孤儿 tool_use 补占位结果后，usage 锚点随旧边界前移（不排到占位结果之前）。 */
    @Test
    void orphanRepairShiftsUsageAnchorsToStayAfterSyntheticToolResult() throws Exception {
        Path file = dir.resolve("orphan.jsonl");
        Session s = Session.open(file);
        var input = MAPPER.createObjectNode().put("file_path", "a.txt");
        Message a1 = Message.assistant(List.of(new ContentBlock.ToolUse("call_1", "Read", input)));
        Message a2 = Message.assistant(List.of(new ContentBlock.Text("下一轮")));
        s.add(a1);
        s.add(a2);
        s.addUsage(measured(9, 1, DAY1));

        // 重排为旧形态：header → assistant(tool_use) → usage → 下一条 assistant（usage 锚点=1）
        List<String> original = Files.readAllLines(file);
        List<String> legacy = new ArrayList<>();
        legacy.add(original.get(0));
        for (int i = 1; i < original.size(); i++) {
            if (original.get(i).contains("call_1")) {
                legacy.add(original.get(i));
            }
        }
        for (int i = 1; i < original.size(); i++) {
            if (original.get(i).contains("\"type\":\"usage\"")) {
                legacy.add(original.get(i));
            }
        }
        for (int i = 1; i < original.size(); i++) {
            if (original.get(i).contains("下一轮")) {
                legacy.add(original.get(i));
            }
        }
        Files.write(file, legacy, StandardCharsets.UTF_8);

        Session resumed = Session.resume(file);
        assertEquals(3, resumed.messages().size(), "孤儿 tool_use 应补占位结果");
        assertEquals(1, resumed.usages().size());
        resumed.compact(new ArrayList<>(resumed.messages()), "摘要");

        List<String> lines = Files.readAllLines(file);
        int placeholder = indexOfLine(lines, "该工具调用没有留下结果");
        int usage = indexOfLine(lines, "\"input\":9");
        int next = indexOfLine(lines, "下一轮");
        assertTrue(placeholder >= 0 && usage > placeholder && usage < next,
                "usage 锚点应随占位消息前移：占位结果之后、下一条消息之前，实际: " + lines);
    }
    // ---------------------------------------------------------------- 工具

    private static int indexOfLine(List<String> lines, String needle) {
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).contains(needle)) {
                return i;
            }
        }
        return -1;
    }

    /** 数一数磁盘上有多少行 {@code type=usage}。 */
    private static int countUsageLines(Path transcript) throws IOException {
        int n = 0;
        for (String line : Files.readAllLines(transcript)) {
            if (line.contains("\"type\":\"usage\"")) {
                n++;
            }
        }
        return n;
    }

    /** 小工具：直接对给定记录算一遍派生视图的 totals。 */
    private static JsonNode totalsOf(Session s) {
        return UsageLedger.derive(s.usages(), s.transcriptFile(), 0L).path("totals");
    }
}
