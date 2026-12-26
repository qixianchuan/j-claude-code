package dev.jclaudecode.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.jclaudecode.TestProvider;
import dev.jclaudecode.llm.AssistantTurn;
import dev.jclaudecode.llm.ChatProvider;
import dev.jclaudecode.llm.ProviderInfo;
import dev.jclaudecode.llm.TurnRequest;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.session.SessionSequenceAssert;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@code Cli.run()} 非交互分支的端到端用例(台账 P2-7,2026-11-01)。
 *
 * <p><b>补的是哪一格</b>:此前 {@code run()} 只有 {@code --version} 被驱动过——
 * {@code Providers.fromEnv} 只读环境变量,测试进程内改不了,于是"provider 就绪之后"的
 * 整段装配(建会话 → 写 meta → registerTaskTool → HeadlessOutput 组装 → 退出码映射)
 * 一格都跑不到。经 {@link Cli#providerFactoryForTest} 注入假 provider 后,
 * 跑的是<b>真实</b>的 {@code run()} 全流程,断言的是 CI 消费方真正依赖的两件事:
 * <b>stdout 的形态</b>与<b>退出码</b>。
 *
 * <p><b>退出码契约</b>(见 {@link Cli#run} 的 Javadoc):0=正常,1=运行期/恢复失败,
 * 2=参数或 provider 构建失败(含 headless 命中 max_turns),5=结构化输出不合规。
 *
 * <p><b>为什么不测交互分支</b>:{@code interactive()} 需要 tty 与 stdin,
 * REPL 循环体另有 {@code CliReplTest} / {@code runRepl} 直测。
 */
class CliNonInteractiveRunTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path tmpDir;

    private PrintStream realOut;
    private PrintStream realErr;

    @BeforeEach
    void redirectStreams() {
        realOut = System.out;
        realErr = System.err;
    }

    /** 缝隙必须复原:同一个 fork JVM 里漏一份假 provider,会污染后续所有用例。 */
    @AfterEach
    void restoreSeams() {
        System.setOut(realOut);
        System.setErr(realErr);
        Cli.providerFactoryForTest(null);
    }

    /** 一次 {@code run()} 的完整观测:退出码 + 两条流(测试期内存捕获,不落盘)。 */
    private record Run(int code, String out, String err) {
    }

    private Run runCli(String... args) {
        ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        int code;
        try {
            System.setOut(new PrintStream(outBuf, true, StandardCharsets.UTF_8));
            System.setErr(new PrintStream(errBuf, true, StandardCharsets.UTF_8));
            code = Cli.run(args);
        } finally {
            System.setOut(realOut);
            System.setErr(realErr);
        }
        return new Run(code, outBuf.toString(StandardCharsets.UTF_8), errBuf.toString(StandardCharsets.UTF_8));
    }

    /** 让 {@code run()} 用给定假 provider,并记下收到的 {@code --model} 覆盖值。 */
    private void inject(ChatProvider provider, java.util.List<String> seenModelOverride) {
        Cli.providerFactoryForTest(modelOverride -> {
            seenModelOverride.add(modelOverride);
            return provider;
        });
    }

    private Run runWith(ChatProvider provider, String... args) {
        inject(provider, new java.util.ArrayList<>());
        return runCli(args);
    }

    @Test
    void missingServeTokenDoesNotCreateSession() throws IOException {
        String token = System.getenv("JCC_HTTP_TOKEN");
        org.junit.jupiter.api.Assumptions.assumeTrue(token == null || token.isBlank());
        Path cwd = Path.of("").toAbsolutePath().normalize();
        var before = Session.listSessions(cwd);
        Run result = runWith(new TestProvider(false), "--serve");
        assertEquals(2, result.code());
        assertTrue(result.err().contains("JCC_HTTP_TOKEN"));
        assertEquals(before, Session.listSessions(cwd), "缺少服务令牌时不能创建空会话");
    }

    /** json 格式的输出是最后一行单行 JSON;取出来解析。 */
    private static JsonNode jsonResult(String out) throws IOException {
        String[] lines = out.strip().split("\r?\n");
        assertNotNull(lines.length > 0, "stdout 应有输出");
        return MAPPER.readTree(lines[lines.length - 1]);
    }

    /** 从 stderr 的"会话: &lt;id&gt; | 转写: &lt;path&gt;"里取新建会话的转写文件路径。 */
    private static Path transcriptOf(String err) {
        for (String line : err.split("\r?\n")) {
            int i = line.indexOf("转写: ");
            if (i >= 0) {
                return Path.of(line.substring(i + "转写: ".length()).strip());
            }
        }
        fail("stderr 未打印会话转写路径: " + err);
        return null;
    }

    private static String sessionIdOf(String err) {
        for (String line : err.split("\r?\n")) {
            int i = line.indexOf("会话: ");
            if (i >= 0) {
                String rest = line.substring(i + "会话: ".length());
                int bar = rest.indexOf('|');
                return (bar >= 0 ? rest.substring(0, bar) : rest).strip();
            }
        }
        fail("stderr 未打印会话 id: " + err);
        return null;
    }

    // ---------------- -p / --print:完整无头任务 ----------------

    /** 一次 {@code -p} 任务走通全流程:退出码 0、单行 JSON 结果、provider 收到一轮主调用。 */
    @Test
    void printRunsFullTaskAndReturnsZero() throws IOException {
        TestProvider provider = new TestProvider(false);
        Run r = runWith(provider, "-p", "总结一下这个项目的结构");

        assertEquals(0, r.code(), "正常结束应返回 0;stderr=" + r.err());
        assertEquals(1, provider.mainCalls, "主调用应恰好一次(工具无关的纯文本回答)");

        JsonNode node = jsonResult(r.out());
        assertEquals("end_turn", node.path("stopReason").asText());
        assertEquals("处理完成。", node.path("text").asText());
        assertEquals(0, node.path("toolTurns").asInt());
    }

    /**
     * 会话真的落盘:首行 session_meta(provider/model 来自注入的 provider),
     * 转写里有配对的 user/assistant 两条消息——这是 {@code run()} 自己负责的装配段,
     * 不是 {@code AgentLoop} 的职责。
     */
    @Test
    void printPersistsMetaAndTranscript() throws IOException {
        TestProvider provider = new TestProvider(false);
        Run r = runWith(provider, "-p", "把 README 的第一段读给我听");
        assertEquals(0, r.code(), "stderr=" + r.err());

        Path transcript = transcriptOf(r.err());
        assertTrue(Files.isRegularFile(transcript), "转写文件应存在: " + transcript);
        String metaLine = Files.readAllLines(transcript, StandardCharsets.UTF_8).get(0);
        assertTrue(metaLine.contains("\"type\":\"session_meta\""), "首行应是 session_meta: " + metaLine);
        assertTrue(metaLine.contains("\"provider\":\"test\""), "meta 应记录 provider id: " + metaLine);
        assertTrue(metaLine.contains("\"model\":\"test-model\""), "meta 应记录生效模型: " + metaLine);

        Session session = Session.resume(transcript);
        assertEquals(2, session.messages().size(), "应落盘 user + assistant 两条");
        assertEquals(dev.jclaudecode.model.Role.USER, session.messages().get(0).role(),
                "第一条应是用户任务");
        assertTrue(textOf(session.messages().get(0)).contains("把 README 的第一段读给我听"),
                "用户任务原文应进转写: " + textOf(session.messages().get(0)));
        assertTrue(textOf(session.messages().get(1)).contains("处理完成。"),
                "模型答复应落盘: " + textOf(session.messages().get(1)));
    }

    /** 一条消息里的纯文本块拼起来(避开 {@code toString()} 形态变化带给他人的脆弱断言)。 */
    private static String textOf(dev.jclaudecode.model.Message message) {
        StringBuilder sb = new StringBuilder();
        for (ContentBlock block : message.content()) {
            if (block instanceof ContentBlock.Text t) {
                sb.append(t.text());
            }
        }
        return sb.toString();
    }

    /** stderr 报出的会话 id 必须就是落盘会话的 id(CI 靠这一行做 --resume 的续跑)。 */
    @Test
    void stderrReportsTheSameSessionIdThatWasPersisted() throws IOException {
        TestProvider provider = new TestProvider(false);
        Run r = runWith(provider, "--print", "跑一轮就好");
        assertEquals(0, r.code(), "stderr=" + r.err());

        Session session = Session.resume(transcriptOf(r.err()));
        assertEquals(session.sessionId(), sessionIdOf(r.err()),
                "stderr 报的会话 id 应与落盘会话一致,否则用户复制到的 id 不可用");
        assertTrue(r.err().contains("对话模型: test"), "stderr 应报出模型展示名: " + r.err());
    }

    /** stream-json:首帧 system/init 带 session_id/model/tools,末帧 result——run() 负责把这些传进去。 */
    @Test
    void streamJsonEmitsInitAndResultEvents() throws IOException {
        TestProvider provider = new TestProvider(false);
        inject(provider, new java.util.ArrayList<>());
        Run r = runCli("-p", "以流式输出", "--output-format", "stream-json");
        assertEquals(0, r.code(), "stderr=" + r.err());

        String[] lines = r.out().strip().split("\r?\n");
        JsonNode init = MAPPER.readTree(lines[0]);
        assertEquals("system", init.path("type").asText());
        assertEquals("init", init.path("subtype").asText());
        assertFalse(init.path("session_id").asText().isBlank(), "init 应带会话 id");
        // init 的 model 存的是 info().displayName()(假 provider 的展示名就是 "test"),
        // 而 meta 存 info().model() —— 两个字段不同源,此处按展示名断言
        assertEquals("test", init.path("model").asText());
        assertEquals(Cli.VERSION, init.path("version").asText());
        java.util.List<String> tools = new java.util.ArrayList<>();
        init.path("tools").forEach(t -> tools.add(t.asText()));
        assertTrue(tools.contains("Bash"), "init 的 tools 应含内置工具: " + tools);
        assertTrue(tools.contains("task"), "provider 就绪后注册的子代理工具也该在列: " + tools);

        JsonNode result = MAPPER.readTree(lines[lines.length - 1]);
        assertEquals("result", result.path("type").asText());
        assertEquals("处理完成。", result.path("result").asText());
        assertEquals("end_turn", result.path("stop_reason").asText(),
                "stream-json 的 result 事件用 snake_case 字段名");
    }

    /** {@code --model} 的覆盖值必须原样交给 provider 工厂(旗标 > 环境变量的优先级契约)。 */
    @Test
    void modelFlagIsForwardedToProviderFactory() {
        java.util.List<String> seen = new java.util.ArrayList<>();
        Cli.providerFactoryForTest(modelOverride -> {
            seen.add(modelOverride);
            return new TestProvider(false);
        });
        Run r = runCli("-p", "随便说点什么", "--model", "pool-model-7");

        assertEquals(0, r.code(), "stderr=" + r.err());
        assertEquals(List.of("pool-model-7"), seen, "--model 应作为唯一的 provider 构造入参传下去");
    }

    /** {@code --output-format text}:stdout 只有纯答复文本,不掺 JSON。 */
    @Test
    void textFormatPrintsPlainReplyOnly() {
        Run r = runWith(new TestProvider(false), "-p", "任务", "--output-format", "text");
        assertEquals(0, r.code(), "stderr=" + r.err());
        assertEquals("处理完成。", r.out().strip());
        assertFalse(r.out().contains("stopReason"), "text 格式不该输出 JSON");
    }

    // ---------------- 退出码契约:2 / 5 ----------------

    /** schema 读不到就当参数错误(2)退出,别等整轮任务跑完才发现(notes/339 的"提前失败")。 */
    @Test
    void missingSchemaFileReturnsTwo() {
        Run r = runWith(new TestProvider(false), "-p", "任务",
                "--json-schema", tmpDir.resolve("nope.json").toString());

        assertEquals(2, r.code(), "schema 文件缺失应返回 2;out=" + r.out() + " err=" + r.err());
        assertTrue(r.err().contains("JSON Schema 文件不存在"), "stderr=" + r.err());
        assertFalse(r.out().contains("stopReason"), "还没开始跑任务,不该有任何结果输出");
    }

    /** 模型输出不符合 schema → 独立退出码 5,CI 能与"跑成功/跑失败"区分开。 */
    @Test
    void schemaViolationReturnsFive() {
        TestProvider provider = new TestProvider(false);
        provider.mainReply = "这是一段散文,不是 JSON";
        Run r = runWith(provider, "-p", "给我一个对象",
                "--json-schema", "{\"type\":\"object\",\"required\":[\"answer\"]}");

        assertEquals(5, r.code(), "不合规应返回 5;err=" + r.err());
        assertTrue(r.err().contains("结构化输出不符合"), "err=" + r.err());
        // run() 的另一处装配:schema 约束要进系统提示词,否则模型根本不知道要输出什么
        assertTrue(provider.lastMainRequest.system().contains("结构化输出要求"),
                "schema 约束应注入系统提示词");
    }

    /** 合规输出走 0,且不会因为围栏/空白被误判(保守校验的正向一侧)。 */
    @Test
    void schemaCompliantOutputReturnsZero() throws IOException {
        TestProvider provider = new TestProvider(false);
        provider.mainReply = "{\"answer\":\"ok\"}";
        Run r = runWith(provider, "-p", "给我一个对象",
                "--json-schema", "{\"type\":\"object\",\"required\":[\"answer\"]}");

        assertEquals(0, r.code(), "合规应返回 0;err=" + r.err());
        assertEquals("{\"answer\":\"ok\"}", jsonResult(r.out()).path("text").asText(),
                "合规输出应原样作结果文本返回,不因围栏/转义被改");
    }

    /** provider 构建失败(密钥缺失等)→ 2,且把原因原样吐到 stderr。 */
    @Test
    void providerBuildFailureReturnsTwo() {
        Cli.providerFactoryForTest(modelOverride -> {
            throw new IllegalStateException("JCC_PROVIDER=anthropic 需要 ANTHROPIC_API_KEY 但未设置");
        });
        Run r = runCli("-p", "任务");

        assertEquals(2, r.code(), "provider 构建失败属参数/环境错误,应返回 2 而非 1");
        assertTrue(r.err().contains("ANTHROPIC_API_KEY 但未设置"), "err=" + r.err());
    }

    /**
     * headless 命中 max_turns 上限 → 退出码 2(台账明确要求的 CI 契约:"没跑完"
     * 与"跑失败"必须能区分)。假 provider 每轮都要调一个未注册工具,必然耗尽 30 轮。
     */
    @Test
    void maxTurnsExhaustedReturnsTwo() throws IOException {
        Cli.providerFactoryForTest(modelOverride -> new NeverStoppingToolProvider());
        Run r = runCli("-p", "一直调工具直到轮数用尽");

        assertEquals(2, r.code(), "max_turns 应返回 2;err=" + r.err());
        JsonNode node = jsonResult(r.out());
        assertEquals("max_turns", node.path("stopReason").asText());
        assertTrue(node.path("text").asText().contains("已达工具轮次上限"),
                "结果文本应说明是轮数用尽: " + node.path("text").asText());

        // 截断路径最容易留下孤儿 tool_use(notes/336 的会话永久 400 成因),
        // run() 层也顺手守一次:落到盘上的会话必须是可续跑的
        Session session = Session.resume(transcriptOf(r.err()));
        SessionSequenceAssert.assertLegal(session.messages(), "max_turns 退出后转写可续跑");
    }

    /** 每次都请求一个未注册工具,只提供文本增量,绝不 end_turn。 */
    private static final class NeverStoppingToolProvider implements ChatProvider {
        private int calls;

        @Override
        public ProviderInfo info() {
            return new ProviderInfo("test", "test", "test-model");
        }

        @Override
        public AssistantTurn stream(TurnRequest request, Listener listener) {
            calls++;
            return new AssistantTurn(List.of(new ContentBlock.ToolUse(
                    "tu-" + calls, "no_such_tool",
                    com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode())), "tool_use");
        }
    }

    // ---------------- --resume:不存在 id / 已存在会话 ----------------

    /** {@code --resume <不存在 id> -p <任务>} → 1,并且绝不产出"看起来成功"的 JSON。 */
    @Test
    void resumeUnknownIdHeadlessReturnsOne() {
        inject(new TestProvider(false), new java.util.ArrayList<>());
        String ghost = UUID.randomUUID().toString().substring(0, 8);
        Run r = runCli("--resume", ghost, "-p", "继续上次的任务");

        assertEquals(1, r.code(), "恢复不存在的会话应返回 1;err=" + r.err());
        assertTrue(r.err().contains("未找到匹配的会话"), "err=" + r.err());
        assertTrue(r.err().contains("恢复失败"), "err=" + r.err());
        assertEquals("", r.out().strip(), "失败路径不该有 stdout 输出(CI 会把空 JSON 当成功)");
    }

    /** 交互恢复同口径:找不到就是 1,而不是崩栈或静默新建会话。 */
    @Test
    void resumeUnknownIdInteractiveReturnsOne() {
        inject(new TestProvider(false), new java.util.ArrayList<>());
        String ghost = UUID.randomUUID().toString().substring(0, 8);
        Run r = runCli("--resume", ghost);

        assertEquals(1, r.code(), "err=" + r.err());
        assertTrue(r.err().contains("未找到匹配的会话"), "err=" + r.err());
    }

    /**
     * 真正的无头续跑:{@code --resume <id> -p <任务>} 在既有会话上追加一轮。
     * 覆盖 resume 分支的公共前置(定位转写 → 恢复 → meta 取模型)与 {@code resumeHeadless} 的装配。
     */
    @Test
    void resumeExistingSessionRunsHeadlesslyAndAppends() throws IOException {
        TestProvider provider = new TestProvider(false);
        inject(provider, new java.util.ArrayList<>());

        Run first = runCli("-p", "第一轮:建立会话");
        assertEquals(0, first.code(), "err=" + first.err());
        Path transcript = transcriptOf(first.err());
        String id = sessionIdOf(first.err());

        Run second = runCli("--resume", id, "-p", "第二轮:续在同一会话上");
        assertEquals(0, second.code(), "err=" + second.err());

        Session session = Session.resume(transcript);
        assertEquals(4, session.messages().size(), "续跑应在原会话追加 user+assistant,而不是新建: "
                + session.messages().size());
        assertEquals(2, provider.mainCalls, "两次任务应各触发一次主调用");
        SessionSequenceAssert.assertLegal(session.messages(), "-p 后 --resume -p 的消息序列");
    }

    /** 恢复时若 meta 记了模型,该模型名要作为 {@code --model} 缺省值传给 provider(notes/14 D3)。 */
    @Test
    void resumeFallsBackToModelRecordedInMeta() {
        java.util.List<String> seen = new java.util.ArrayList<>();
        Cli.providerFactoryForTest(modelOverride -> {
            seen.add(modelOverride);
            return new TestProvider(false);
        });

        Run created = runCli("-p", "建立会话以记录 meta");
        assertEquals(0, created.code(), "err=" + created.err());
        seen.clear();

        Run resumed = runCli("--resume", sessionIdOf(created.err()), "-p", "续跑");
        assertEquals(0, resumed.code(), "err=" + resumed.err());
        assertEquals(List.of("test-model"), seen,
                "未给 --model 时,恢复路径应沿用会话 meta 里的模型名");
        assertTrue(resumed.err().contains("恢复会话模型: test-model"),
                "stderr 应说明模型来源;err=" + resumed.err());
    }

    /**
     * 第 22 批:USAGE 写明 {@code --resume <会话ID或路径>},相对路径必须可用。
     * 旧实现把相对路径直接交给 {@code cwd.relativize(relative)},抛
     * {@code IllegalArgumentException: 'other' is a different type of Path} → 恢复失败。
     */
    @Test
    void resumeByRelativePathRunsHeadlesslyAndAppends() throws IOException {
        TestProvider provider = new TestProvider(false);
        inject(provider, new java.util.ArrayList<>());

        Run first = runCli("-p", "第一轮:建立会话");
        assertEquals(0, first.code(), "err=" + first.err());
        Path transcript = transcriptOf(first.err()).toAbsolutePath().normalize();
        Path cwd = Path.of("").toAbsolutePath().normalize();
        String relative = cwd.relativize(transcript).toString();
        assertFalse(Path.of(relative).isAbsolute(), "前提:构造的应是相对路径: " + relative);

        Run second = runCli("--resume", relative, "-p", "第二轮:用相对路径续跑");

        assertEquals(0, second.code(), "相对路径恢复应成功;err=" + second.err());
        assertTrue(second.err().contains("[恢复]"), "err=" + second.err());
        assertEquals(2, provider.mainCalls, "两轮应各触发一次主调用");
        Session resumed = Session.resume(transcript);
        assertEquals(4, resumed.messages().size(),
                "相对路径续跑应追加到原会话(user+assistant),而不是失败或新建");
    }

    /** 第 22 批:非法路径字符(所有平台都用 NUL)应报「无效的会话路径」而不是裸异常文案。 */
    @Test
    void resumeInvalidPathReturnsOneWithReadableMessage() {
        inject(new TestProvider(false), new java.util.ArrayList<>());

        Run r = runCli("--resume", "bad\u0000name.jsonl", "-p", "续跑");

        assertEquals(1, r.code(), "err=" + r.err());
        assertTrue(r.err().contains("无效的会话路径"),
                "应给出可读的路径错误,实际 err=" + r.err());
        assertEquals("", r.out().strip(), "失败路径不得产出 stdout JSON");
    }

    /** 第 24 批:非法 --system-prompt 路径不得打断启动,应告警并退回默认继续跑。 */
    @Test
    void invalidSystemPromptPathWarnsAndContinues() {
        TestProvider provider = new TestProvider(false);
        inject(provider, new java.util.ArrayList<>());

        Run r = runCli("--system-prompt", "bad\u0000override.txt", "-p", "你好");

        assertEquals(0, r.code(), "非法路径应告警退回默认而不是崩溃;err=" + r.err());
        assertTrue(r.err().contains("--system-prompt 路径无效"), "err=" + r.err());
        assertEquals(1, provider.mainCalls, "应继续完成本轮主调用");
    }

    /** 第 24 批:非法 --json-schema 路径应按参数错误返回 2 + 可读文案,不得抛裸异常。 */
    @Test
    void invalidJsonSchemaPathReturnsTwoWithReadableMessage() {
        inject(new TestProvider(false), new java.util.ArrayList<>());

        Run r = runCli("--json-schema", "bad\u0000schema.json", "-p", "你好");

        assertEquals(2, r.code(), "err=" + r.err());
        assertTrue(r.err().contains("无效的 JSON Schema 路径"), "err=" + r.err());
        assertEquals("", r.out().strip(), "参数错误不得产出 stdout JSON");
    }

    /** 未给 {@code -p} 也未给 {@code --resume} 时会走 {@code interactive()};本类不驱动它,只钉住参数错误的边界。 */
    @Test
    void unknownArgumentReturnsTwoWithoutTouchingProvider() {
        java.util.List<String> seen = new java.util.ArrayList<>();
        Cli.providerFactoryForTest(modelOverride -> {
            seen.add(modelOverride);
            return new TestProvider(false);
        });
        Run r = runCli("--definitely-not-a-flag");

        assertEquals(2, r.code());
        assertTrue(r.err().contains("未知参数"), "err=" + r.err());
        assertTrue(seen.isEmpty(), "参数错误应在 provider 构造之前就返回");
    }
}
