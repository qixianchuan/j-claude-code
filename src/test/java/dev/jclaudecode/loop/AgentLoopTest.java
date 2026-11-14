package dev.jclaudecode.loop;

import dev.jclaudecode.TestProvider;
import dev.jclaudecode.llm.AssistantTurn;
import dev.jclaudecode.llm.ChatProvider;
import dev.jclaudecode.llm.HttpStatusException;
import dev.jclaudecode.llm.ProviderInfo;
import dev.jclaudecode.llm.TurnRequest;
import dev.jclaudecode.llm.WithRetry;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.tool.PermissionGate;
import dev.jclaudecode.tool.ReadTool;
import dev.jclaudecode.tool.ToolRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** AgentLoop 测试:消息规范化、文本拼接、自动压缩触发(FR-07b)。 */
class AgentLoopTest {

    @Test
    void normalizeMergesAdjacentSameRoleMessages() {
        List<Message> messages = List.of(
                Message.userText("u1"),
                Message.assistant(List.of(new ContentBlock.Text("a1"))),
                Message.userText("u2"),
                Message.userText("u3"));

        List<Message> normalized = AgentLoop.normalizeMessages(messages);
        assertEquals(3, normalized.size(), "u2/u3 应合并为一条 user 消息");
        assertEquals("user", normalized.get(0).role().apiName());
        assertEquals("assistant", normalized.get(1).role().apiName());
        assertEquals("user", normalized.get(2).role().apiName());
        assertEquals(2, normalized.get(2).content().size());
    }

    @Test
    void normalizeDropsEmptyMessages() {
        List<Message> messages = List.of(
                Message.userText("keep"),
                new Message(dev.jclaudecode.model.Role.USER, List.of()));
        List<Message> normalized = AgentLoop.normalizeMessages(messages);
        assertEquals(1, normalized.size());
    }

    /**
     * 外部 review P1:流请求无总时长上限守卫 —— 纯函数判定,避免用真实 sleep 拖慢测试。
     * 只要「startNanos 到 nowNanos 已超 30 分钟」就判超时,未超不判。
     */
    @Test
    void turnDurationGuardThreshold() {
        long now = System.nanoTime();
        // 未超:从 start 到 now 差了不到 30 分钟 → 不判超时
        assertFalse(AgentLoop.turnDurationExceeded(
                now - AgentLoop.MAX_TURN_DURATION.minusNanos(1).toNanos(), now),
                "差 29:59.999…不应判超时");
        // 恰好等于上限:判定用严格 > ,不多不少不算"超过",不判超时
        assertFalse(AgentLoop.turnDurationExceeded(
                now - AgentLoop.MAX_TURN_DURATION.toNanos(), now),
                "恰好 30 分钟(不多)不应判超时");
        // 刚超过 1 纳秒 → 判超时(验证严格 > 边界)
        assertTrue(AgentLoop.turnDurationExceeded(
                now - AgentLoop.MAX_TURN_DURATION.plusNanos(1).toNanos(), now),
                "超过 30 分钟+1ns 应判超时");
        // 明显超过 → 判超时
        assertTrue(AgentLoop.turnDurationExceeded(
                now - AgentLoop.MAX_TURN_DURATION.plusSeconds(1).toNanos(), now),
                "超 30 分钟+1s 应判超时");
    }
    /** R517 审查补丁:含 ToolResult 块的 user 消息不得与相邻 user(steer 插话)合并。 */
    @Test
    void normalizeKeepsToolResultUserSeparateFromAdjacentUser() {
        List<Message> messages = List.of(
                Message.userText("u1"),
                Message.assistant(List.of(new ContentBlock.Text("a1"))),
                new Message(dev.jclaudecode.model.Role.USER,
                        List.of(new ContentBlock.ToolResult("t1", "ok", false))),
                Message.userText("继续"));
        List<Message> normalized = AgentLoop.normalizeMessages(messages);
        assertEquals(4, normalized.size(), "含 ToolResult 的 user 不得与相邻 user 合并");
        assertEquals(1, normalized.get(2).content().size());
        assertTrue(normalized.get(2).content().get(0) instanceof ContentBlock.ToolResult);
        assertEquals(1, normalized.get(3).content().size());
        assertEquals("继续", ((ContentBlock.Text) normalized.get(3).content().get(0)).text());
    }

    @Test
    void textOfConcatenatesOnlyTextBlocks() {
        List<ContentBlock> blocks = List.of(
                new ContentBlock.Text("你好"),
                new ContentBlock.Text("世界"));
        assertEquals("你好世界", AgentLoop.textOf(blocks));
    }

    // ---- 自动压缩集成(FR-07b,notes/12)----

    private record LoopFixture(AgentLoop loop, Session session) {
    }

    /** 构造超阈值会话(早期消息 ~300 tokens >> 有效窗口 80)+ 测试构造器 AgentLoop。 */
    private static LoopFixture fixture(TestProvider provider, int keepTokens, Path dir) throws Exception {
        Session session = Session.open(dir.resolve("s.jsonl"));
        for (int i = 0; i < 5; i++) {
            session.add(Message.userText("早期历史消息,内容较长,用来抬高 token 估算。" + "x".repeat(200) + i));
        }
        ToolRegistry registry = new ToolRegistry();
        registry.register(new ReadTool()); // 让主请求带工具定义,与"总结调用 tools=[]"可区分
        AgentLoop loop = new AgentLoop(
                provider, registry, PermissionGate.defaults(), Approver.alwaysDeny(),
                session, dir, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS, ToolObserver.noop(),
                100,          // contextLimit
                20,           // buffer → 有效窗口 80
                keepTokens,   // 尾段预算
                4096);        // 总结输出上限
        return new LoopFixture(loop, session);
    }

    @Test
    void runOnceAutoCompactsWhenOverThreshold(@TempDir Path dir) throws Exception {
        TestProvider provider = new TestProvider(false);
        LoopFixture fx = fixture(provider, 50, dir);

        AgentLoop.TurnResult result = fx.loop().runOnce("继续", delta -> {
        });

        assertEquals("end_turn", result.stopReason());
        assertEquals(1, fx.session().compactions().size(), "超窗应触发一次全量压缩");
        assertTrue(fx.session().messages().size() < 6, "压缩后消息应变少");
        assertTrue(provider.summaryCalls >= 1, "应发生一次总结调用");
        assertNotNull(provider.lastMainRequest);
        assertNotNull(provider.lastMainRequest.system(), "摘要应前置到 system");
        assertTrue(provider.lastMainRequest.system().contains("早期上下文摘要"));
    }

    // ---- 工具耗时格式化(notes/179 D1)----

    @Test
    void formatDurationThreeTiers() {
        assertEquals("350ms", AgentLoop.formatDuration(350_000_000L), "毫秒档");
        assertEquals("0ms", AgentLoop.formatDuration(-5_000_000L), "负值按 0 处理");
        assertEquals("1.2s", AgentLoop.formatDuration(1_200_000_000L), "秒档一位小数");
        assertEquals("2m 5s", AgentLoop.formatDuration(125_000_000_000L), "分钟档");
        assertEquals("1m 0s", AgentLoop.formatDuration(60_000_000_000L), "60s 整分钟");
    }

    // ---- /compact 统计(notes/44)----

    /** 手动压缩成功后返回 before/after token 统计,before > after(notes/44 D1~D3)。 */
    @Test
    void fullCompactNowReturnsTokenStats(@TempDir Path dir) throws Exception {
        TestProvider provider = new TestProvider(false);
        LoopFixture fx = fixture(provider, 50, dir);

        AgentLoop.CompactStats stats = fx.loop().fullCompactNow();

        assertNotNull(stats, "压缩应成功(有可压缩历史 + 总结调用成功)");
        assertTrue(stats.beforeTokens() > 0, "压缩前 token 应 > 0");
        assertTrue(stats.beforeTokens() > stats.afterTokens(), "压缩后 token 应变少: before="
                + stats.beforeTokens() + " after=" + stats.afterTokens());
        assertTrue(stats.savedPct() > 0, "节省百分比应 > 0: " + stats.savedPct());
        assertNotNull(stats.summary(), "统计应携带摘要文本");
        assertNotNull(stats.beforeSummary(), "统计应携带压缩前摘要(notes/127 D1)");
        // beforeSummary = 上一次压缩摘要的预览(notes/80 D2,AgentLoop L546);首次压缩无历史 → 空串
        assertEquals("", stats.beforeSummary(),
                "首次压缩无前置摘要, beforeSummary 应为空串(notes/142 D2 修正)");
        assertTrue(stats.summary().contains("Objective"), "摘要内容应来自总结模型");
    }

    /** 无需压缩(历史太短)→ null,不崩(notes/44 D5)。 */
    @Test
    void fullCompactNowReturnsNullWhenNothingToCompact(@TempDir Path dir) throws Exception {
        TestProvider provider = new TestProvider(false);
        Session session = Session.open(dir.resolve("s.jsonl"));
        session.add(Message.userText("就一条消息,远低于压缩阈值"));
        AgentLoop loop = new AgentLoop(
                provider, new ToolRegistry(), PermissionGate.defaults(), Approver.alwaysDeny(),
                session, dir, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS, ToolObserver.noop(),
                200_000, 20_000, 8_000, 4096);

        assertNull(loop.fullCompactNow(), "无可压缩内容时应返回 null");
    }

    /** savedPct 防除零:before=0 → 0%(notes/44 CompactStats)。 */
    @Test
    void compactStatsSavedPctHandlesZeroBefore() {
        AgentLoop.CompactStats stats = new AgentLoop.CompactStats(0, 0, "s", null);
        assertEquals(0, stats.savedPct(), "before=0 时 savedPct 应为 0(防除零)");
    }

    @Test
    void runOnceSkipsAutoCompactGracefullyOnProviderFailure(@TempDir Path dir) throws Exception {
        TestProvider provider = new TestProvider(true); // 总结调用抛异常 → 跳过压缩
        LoopFixture fx = fixture(provider, 50, dir);

        AgentLoop.TurnResult result = fx.loop().runOnce("继续", delta -> {
        });

        assertEquals("end_turn", result.stopReason());
        assertEquals(0, fx.session().compactions().size(), "失败应跳过压缩,不崩");
        assertEquals(7, fx.session().messages().size(), "会话保持原样:5 历史 + 1 用户 + 1 助手回复");
        assertTrue(provider.mainCalls >= 1, "主对话仍正常进行");
    }

    // ---- A4 并行工具执行(FR-17/notes/31)----

    /** 脚本化 provider:首轮发 N 个只读工具调用,第二轮收尾;行为等价断言。 */
    private static final class ScriptedToolProvider implements ChatProvider {
        final dev.jclaudecode.llm.ProviderInfo info = new dev.jclaudecode.llm.ProviderInfo("test", "test", "test-model");
        final List<ContentBlock> firstTurn = new java.util.ArrayList<>();
        boolean second;

        @Override
        public dev.jclaudecode.llm.ProviderInfo info() {
            return info;
        }

        @Override
        public dev.jclaudecode.llm.AssistantTurn stream(
                dev.jclaudecode.llm.TurnRequest request, dev.jclaudecode.llm.ChatProvider.Listener listener) {
            if (!second) {
                second = true;
                return new dev.jclaudecode.llm.AssistantTurn(firstTurn, "tool_use");
            }
            return new dev.jclaudecode.llm.AssistantTurn(
                    List.of(new ContentBlock.Text("处理完成。")), "end_turn");
        }
    }

    /** 单轮 3 个只读工具调用:全部执行成功、结果按 toolUses 原顺序回填(notes/31 D2)。 */
    @Test
    void parallelReadsAllSucceedInOriginalOrder(@TempDir Path dir) throws Exception {
        java.nio.file.Path a = dir.resolve("a.txt");
        java.nio.file.Path b = dir.resolve("b.txt");
        java.nio.file.Path c = dir.resolve("c.txt");
        java.nio.file.Files.writeString(a, "AAA", java.nio.charset.StandardCharsets.UTF_8);
        java.nio.file.Files.writeString(b, "BBB", java.nio.charset.StandardCharsets.UTF_8);
        java.nio.file.Files.writeString(c, "CCC", java.nio.charset.StandardCharsets.UTF_8);

        Session session = Session.open(dir.resolve("s.jsonl"));
        session.add(Message.userText("读三个文件"));
        ToolRegistry registry = new ToolRegistry();
        registry.register(new ReadTool());
        ScriptedToolProvider provider = new ScriptedToolProvider();
        // 注意顺序故意与文件名不同:验证结果按 toolUses 顺序而非并发完成顺序
        provider.firstTurn.add(ContentBlock.ToolUse.withInput("t-a", "Read",
                readInput("a.txt")));
        provider.firstTurn.add(ContentBlock.ToolUse.withInput("t-c", "Read",
                readInput("c.txt")));
        provider.firstTurn.add(ContentBlock.ToolUse.withInput("t-b", "Read",
                readInput("b.txt")));

        AgentLoop loop = new AgentLoop(
                provider, registry, PermissionGate.defaults(), Approver.alwaysAllow(),
                session, dir, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS, ToolObserver.noop(),
                200_000, 20_000, 8_000, 4096);

        AgentLoop.TurnResult result = loop.runOnce("读三个文件", delta -> {
        });
        assertEquals("end_turn", result.stopReason());

        // 会话末条 user 消息含 3 个 tool_result,顺序与 toolUses 一致(t-a/t-c/t-b)
        List<Message> messages = session.messages();
        Message last = messages.get(messages.size() - 2); // 工具结果 user 消息
        List<ContentBlock> content = last.content();
        assertEquals(3, content.size(), "3 个工具调用都应有结果");
        assertEquals("t-a", ((ContentBlock.ToolResult) content.get(0)).toolUseId());
        assertEquals("t-c", ((ContentBlock.ToolResult) content.get(1)).toolUseId());
        assertEquals("t-b", ((ContentBlock.ToolResult) content.get(2)).toolUseId());
        assertTrue(((ContentBlock.ToolResult) content.get(0)).content().contains("AAA"));
        assertTrue(((ContentBlock.ToolResult) content.get(1)).content().contains("CCC"));
        assertTrue(((ContentBlock.ToolResult) content.get(2)).content().contains("BBB"));
    }

    private static com.fasterxml.jackson.databind.JsonNode readInput(String file) {
        return com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode()
                .put("file_path", file);
    }

    /** 记录结束回调的观察者(notes/191,round 249):同时记 onToolEnd 与 onToolEndDuration。 */
    private static final class RecordingObserver implements ToolObserver {
        final List<String> endDurations = new CopyOnWriteArrayList<>();
        final List<String> endNames = new CopyOnWriteArrayList<>();

        @Override
        public void onToolStart(String toolName, com.fasterxml.jackson.databind.JsonNode input) {
        }

        @Override
        public void onToolEnd(String toolName, String toolUseId, boolean success, String resultPreview) {
        }

        @Override
        public void onToolEndDuration(String toolName, String toolUseId, boolean success,
                                      String resultPreview, String durationText) {
            endNames.add(toolName);
            endDurations.add(durationText);
        }
    }

    /** G17 接入验证(notes/191 D1/D4):invoke 成功路径补调 onToolEndDuration,耗时文本为易读格式。 */
    @Test
    void toolEndDurationCallbackReceivesFormattedDuration(@TempDir Path dir) throws Exception {
        java.nio.file.Path a = dir.resolve("a.txt");
        java.nio.file.Files.writeString(a, "AAA", java.nio.charset.StandardCharsets.UTF_8);

        Session session = Session.open(dir.resolve("s.jsonl"));
        session.add(Message.userText("读文件"));
        ToolRegistry registry = new ToolRegistry();
        registry.register(new ReadTool());
        ScriptedToolProvider provider = new ScriptedToolProvider();
        provider.firstTurn.add(ContentBlock.ToolUse.withInput("t-a", "Read", readInput("a.txt")));

        RecordingObserver observer = new RecordingObserver();
        AgentLoop loop = new AgentLoop(
                provider, registry, PermissionGate.defaults(), Approver.alwaysAllow(),
                session, dir, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS, observer,
                200_000, 20_000, 8_000, 4096);

        loop.runOnce("读文件", delta -> {
        });

        assertEquals(1, observer.endDurations.size(),
                "invoke 成功路径应恰好补调一次 onToolEndDuration(notes/190 D2)");
        assertEquals("Read", observer.endNames.get(0), "回调工具名应匹配");
        String duration = observer.endDurations.get(0);
        assertTrue(duration.matches("\\d+ms|\\d+\\.\\d+s|\\d+m \\d+s"),
                "耗时文本应为 formatDuration 三档格式之一(notes/179 D1): " + duration);
    }

    // ---- 重试循环(off-by-one 修复 + 产出增量后不再重试)----

    /** 构造不触发压缩的普通 loop(大上下文配置,消息远低于有效窗口)。 */
    private static AgentLoop plainLoop(ChatProvider provider, Session session, Path dir) {
        return new AgentLoop(provider, new ToolRegistry(), PermissionGate.defaults(),
                Approver.alwaysDeny(), session, dir, null,
                4096, 5, ToolObserver.noop(), 200_000, 20_000, 8_000, 4096);
    }

    /** 一直抛可重试 429 的假 provider;Retry-After: 0 免休眠,统计实际发出的请求次数。 */
    private static final class Always429Provider implements ChatProvider {
        final AtomicInteger calls = new AtomicInteger();

        @Override
        public ProviderInfo info() {
            return new ProviderInfo("test", "test", "test");
        }

        @Override
        public AssistantTurn stream(TurnRequest r, ChatProvider.Listener l) throws IOException {
            calls.incrementAndGet();
            throw new HttpStatusException(429, Map.of("retry-after", "0"), "rate limited");
        }
    }

    /** 一直抛纯网络错误(Connection reset,可重试)的假 provider。 */
    private static final class ConnectionResetProvider implements ChatProvider {
        final AtomicInteger calls = new AtomicInteger();

        @Override
        public ProviderInfo info() {
            return new ProviderInfo("test", "test", "test");
        }

        @Override
        public AssistantTurn stream(TurnRequest r, ChatProvider.Listener l) throws IOException {
            calls.incrementAndGet();
            throw new IOException("Connection reset by peer");
        }
    }

    /** 模拟流中途断开:先吐一段文本增量,再抛可重试的 Connection reset。 */
    private static final class StreamThenResetProvider implements ChatProvider {
        final AtomicInteger calls = new AtomicInteger();

        @Override
        public ProviderInfo info() {
            return new ProviderInfo("test", "test", "test");
        }

        @Override
        public AssistantTurn stream(TurnRequest r, ChatProvider.Listener l) throws IOException {
            calls.incrementAndGet();
            if (l != null) {
                l.onTextDelta("前半段");
            }
            throw new IOException("Connection reset by peer");
        }
    }

    @Test
    void retryLoopMakesExactlyMaxAttemptsRequests(@TempDir Path dir) throws Exception {
        Session session = Session.create(dir.resolve("s.jsonl"));
        Always429Provider provider = new Always429Provider();
        AgentLoop loop = plainLoop(provider, session, dir);

        IOException ex = assertThrows(IOException.class, () -> loop.runOnce("hi", null));
        // MAX_ATTEMPTS=3 语义是"含首次调用共 3 次":旧实现 attempt<=MAX_ATTEMPTS 会在
        // attempt=3 时多发一个请求(429 场景实际发出 4 个),此处复现并固化修复后的次数。
        assertEquals(WithRetry.MAX_ATTEMPTS, provider.calls.get(),
                "含首次调用共 MAX_ATTEMPTS 次请求");
        assertTrue(ex.getMessage().contains("429"), "耗尽后应抛出原始异常");
    }

    @Test
    void noRetryAfterDeltaAlreadyStreamed(@TempDir Path dir) throws Exception {
        Session session = Session.create(dir.resolve("s.jsonl"));
        StreamThenResetProvider provider = new StreamThenResetProvider();
        AgentLoop loop = plainLoop(provider, session, dir);
        // 计数假 listener:统计 onTextDelta 收到的增量
        CopyOnWriteArrayList<String> deltas = new CopyOnWriteArrayList<>();

        assertThrows(IOException.class, () -> loop.runOnce("hi", deltas::add));
        assertEquals(1, provider.calls.get(),
                "已向终端产出过增量后不得重试(重试会整体重发导致重复输出)");
        assertEquals(1, deltas.size(), "同段内容不得流入两次");
        assertEquals("前半段", deltas.get(0));
    }

    @Test
    void pureNetworkErrorWithoutDeltasStillRetries(@TempDir Path dir) throws Exception {
        Session session = Session.create(dir.resolve("s.jsonl"));
        ConnectionResetProvider provider = new ConnectionResetProvider();
        AgentLoop loop = plainLoop(provider, session, dir);

        assertThrows(IOException.class, () -> loop.runOnce("hi", null));
        // 无增量产出时重试行为不变:含首次共 MAX_ATTEMPTS 次
        assertEquals(WithRetry.MAX_ATTEMPTS, provider.calls.get(),
                "未产出增量时仍应按 MAX_ATTEMPTS 正常重试");
    }

    // ---- B 路(第 2 批)取消链路回归 ----

    /**
     * B1(P1):取消标志已置位时,重试链不得再发第二次请求。
     *
     * <p>修复前 {@code catch (IOException)} 全程不读 {@code cancelRequested}:ESC 已置位
     * 仍会按 429 发满 MAX_ATTEMPTS 次请求、睡退避,最后抛 IOException(而非 cancelled)。
     * 修复后在 catch 开头补一次取消判定,命中统一走 {@code finishCancelledTurn}。
     */
    @Test
    void cancelDuringRetryableIOExceptionSendsNoSecondRequest(@TempDir Path dir) throws Exception {
        Session session = Session.create(dir.resolve("s.jsonl"));
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<AgentLoop> loopRef = new AtomicReference<>();
        ChatProvider provider = new ChatProvider() {
            @Override
            public ProviderInfo info() {
                return new ProviderInfo("test", "test", "test");
            }

            @Override
            public AssistantTurn stream(TurnRequest r, ChatProvider.Listener l) throws IOException {
                calls.incrementAndGet();
                // 模拟 ESC 在 provider 相位把取消标志置位
                loopRef.get().cancelCurrentTurn();
                // 可重试 429,Retry-After: 0 免退避,便于断言"没有第二次请求"
                throw new HttpStatusException(429, Map.of("retry-after", "0"), "rate limited");
            }
        };
        AgentLoop loop = plainLoop(provider, session, dir);
        loopRef.set(loop);

        AgentLoop.TurnResult result = assertDoesNotThrow(() -> loop.runOnce("hi", null),
                "取消后应以 cancelled 收口,不得重试耗尽后抛 IOException");

        assertEquals("cancelled", result.stopReason(),
                "取消 + 可重试 IOException 必须以 cancelled 收口");
        assertEquals(1, calls.get(),
                "取消 + 可重试 IOException 不得再发第二次请求");
    }

    /**
     * B1(P1):provider 正常返回(未抛 CancellationException)但 ESC 已置位时,
     * 成功路径也不得把 end_turn 的完整答复返回给用户。
     *
     * <p>产品语义(写进生产注释):流期间用户按了 ESC,取消意图就成立 —— 即使模型这一轮
     * 已经把整段文本吐完,也按"部分输出保留"口径收口:保留已产出文本、停因 cancelled,
     * 不返回完整答复、不继续后续工具轮。修复前成功路径没有任何取消检查点,ESC 彻底无效。
     */
    @Test
    void cancelDuringSuccessfulStreamDoesNotReturnEndTurn(@TempDir Path dir) throws Exception {
        Session session = Session.create(dir.resolve("s.jsonl"));
        AtomicReference<AgentLoop> loopRef = new AtomicReference<>();
        ChatProvider provider = new ChatProvider() {
            @Override
            public ProviderInfo info() {
                return new ProviderInfo("test", "test", "test");
            }

            @Override
            public AssistantTurn stream(TurnRequest r, ChatProvider.Listener l) {
                // 流期间 ESC 置位;provider 仍"正常"返回 end_turn,不抛 CancellationException
                loopRef.get().cancelCurrentTurn();
                if (l != null) {
                    l.onTextDelta("完整答复");
                }
                return new AssistantTurn(List.of(new ContentBlock.Text("完整答复")), "end_turn");
            }
        };
        AgentLoop loop = plainLoop(provider, session, dir);
        loopRef.set(loop);

        AgentLoop.TurnResult result = loop.runOnce("hi", null);

        assertEquals("cancelled", result.stopReason(),
                "成功路径取消时不得以 end_turn 返回完整答复(ESC 必须有效)");
        assertTrue(result.finalText().contains("完整答复"),
                "成功路径取消应保留已产出文本,与部分输出保留一致");
    }

    /**
     * B2(P2):{@code runOnce(userText, null)} 时取消轮询链路不得消失。
     *
     * <p>修复前 {@code trackedListener = listener == null ? null : ...},provider 里
     * {@code if (listener != null && listener.isCancelled())} 因此没有消费者,ESC 100% 失效。
     * 修复后始终构造内部 DeltaTrackingListener(delegate 可为 noop),使 listener==null
     * 只影响增量回调、不影响取消链路。
     */
    @Test
    void runOnceWithNullListenerStillHonoursCancel(@TempDir Path dir) throws Exception {
        Session session = Session.create(dir.resolve("s.jsonl"));
        AtomicBoolean sawCancelledPoll = new AtomicBoolean(false);
        AtomicReference<AgentLoop> loopRef = new AtomicReference<>();
        ChatProvider provider = new ChatProvider() {
            @Override
            public ProviderInfo info() {
                return new ProviderInfo("test", "test", "test");
            }

            @Override
            public AssistantTurn stream(TurnRequest r, ChatProvider.Listener l) {
                loopRef.get().cancelCurrentTurn();
                // 真实 provider 的协作式取消:轮询 listener.isCancelled(),命中抛 CancellationException
                if (l != null && l.isCancelled()) {
                    sawCancelledPoll.set(true);
                    throw new java.util.concurrent.CancellationException("用户取消了本轮");
                }
                return new AssistantTurn(List.of(new ContentBlock.Text("正常答复")), "end_turn");
            }
        };
        AgentLoop loop = plainLoop(provider, session, dir);
        loopRef.set(loop);

        // 关键:listener 传 null —— 修复前取消轮询 listener 整个消失
        AgentLoop.TurnResult result = loop.runOnce("hi", null);

        assertEquals("cancelled", result.stopReason(),
                "listener=null 时 ESC 仍必须生效(取消轮询 listener 与 UI 增量 listener 解耦)");
        assertTrue(sawCancelledPoll.get(),
                "provider 应能经 listener.isCancelled() 轮询到取消,而不是只靠成功路径兜底");
    }
}