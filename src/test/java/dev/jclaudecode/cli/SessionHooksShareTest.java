package dev.jclaudecode.cli;

import dev.jclaudecode.llm.AssistantTurn;
import dev.jclaudecode.llm.ChatProvider;
import dev.jclaudecode.llm.ProviderInfo;
import dev.jclaudecode.llm.TurnRequest;
import dev.jclaudecode.loop.AgentLoop;
import dev.jclaudecode.loop.Approver;
import dev.jclaudecode.loop.ToolObserver;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.tool.Hooks;
import dev.jclaudecode.tool.PermissionGate;
import dev.jclaudecode.tool.SettingsManager;
import dev.jclaudecode.tool.ToolRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 批次 7 §2.13「会话级 Hooks 上移」回归:一个用户会话里 {@code Hooks.load(cwd)} 恰好一次、
 * {@code SessionStart} 恰好触发一次;{@code /model} 切换重建 loop、多次用户输入、派发子代理
 * 都不再增加次数。
 *
 * <p><b>确定性观测(不赌时序)</b>:沿用第 6 批 {@code Hooks.setLoaderForTest} 注入
 * "始终返回同一个计数 Hooks 实例"的工厂。空规则 + 同步 noop starter ⇒
 * {@code sessionStart} 只在方法入口同步计数、不真起异步进程。于是:
 * <ul>
 *   <li>{@code loadCount} = load 工厂同步调用次数 → 断言"整个会话恰好 1 次";</li>
 *   <li>{@code shared.sessionStartCalls()} = 会话启动同步触发次数 → 断言"恰好 1 次"。</li>
 * </ul>
 * 并发用例用虚拟线程池 + {@code Future.get(10, SECONDS)} 有界等待,不用 sleep。
 *
 * <p><b>纪律</b>:surefire 刻意不开并行、共用一个 fork JVM;两个 static 接缝都在
 * {@code @AfterEach} 传 null 复原,避免污染后续用例。
 */
class SessionHooksShareTest {

    @TempDir
    Path dir;

    /** 本会话唯一共享的 Hooks 实例:所有装配点的 Hooks.load 都返回它。 */
    private Hooks shared;
    private final AtomicInteger loadCount = new AtomicInteger();

    /** 假 provider:info 合法、一轮 end_turn 收尾,不发真实网络请求。 */
    private static ChatProvider provider(String display, String model) {
        return new ChatProvider() {
            @Override
            public AssistantTurn stream(TurnRequest request, Listener listener) {
                return new AssistantTurn(List.of(new ContentBlock.Text("答复")), "end_turn");
            }

            @Override
            public ProviderInfo info() {
                return new ProviderInfo("test", display, model);
            }
        };
    }

    @BeforeEach
    void setUp() {
        // 空规则 + 同步 noop starter:不依赖真实 ~/.jcc/settings.json,也不会 fire-and-forget 起进程
        shared = new Hooks(SettingsManager.HooksSettings.empty(), dir,
                (command, stdin) -> new Hooks.Result(0, "", ""));
        loadCount.set(0);
        Hooks.setLoaderForTest(cwd -> {
            loadCount.incrementAndGet();
            return shared;
        });
        // /model 有参切换复用既有 provider 工厂缝隙:返回"另一个实例" → 确定性触发重建主 loop
        Cli.providerFactoryForTest(name -> provider("Switched", name == null ? "m" : name));
    }

    @AfterEach
    void tearDown() {
        Hooks.setLoaderForTest(null);
        Cli.providerFactoryForTest(null);
    }

    private ToolRegistry tools() {
        return Cli.defaultTools();
    }

    private Session session() throws Exception {
        return Session.create(dir);
    }

    /** 用脚本输入驱动 runRepl(既有 12 参签名,红/绿两阶段同一个调用点)。 */
    private int repl(String script) throws Exception {
        BufferedReader reader = new BufferedReader(new StringReader(script));
        PrintStream out = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
        return Cli.runRepl(provider("Test", "m"), tools(), PermissionGate.defaults(),
                Cli.approverFor(false, reader), session(), dir,
                ToolObserver.noop(), "system", reader, out, false, false);
    }

    /** 驱动真实 Cli.run 的 headless(-p) 路径,两条流都捕获、不外溢。 */
    private int headlessRun() throws Exception {
        PrintStream realOut = System.out;
        PrintStream realErr = System.err;
        try {
            System.setOut(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
            System.setErr(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
            return Cli.run(new String[]{"-p", "任务"});
        } finally {
            System.setOut(realOut);
            System.setErr(realErr);
        }
    }

    /**
     * 交互会话:/model 切换(重建主 loop + 重注册 TaskTool) + 多次用户输入后,
     * 整个会话只 load 一次、只触发一次 SessionStart。
     */
    @Test
    void replWithModelSwitchAndMultiplePromptsLoadsAndFiresExactlyOnce() throws Exception {
        int code = repl("任务一\n/model sw-model\n任务二\n任务三\nquit\n");
        assertEquals(0, code, "脚本应正常跑到 /quit 退出");

        assertAll(
                () -> assertEquals(1, loadCount.get(),
                        "整个会话 Hooks.load(cwd) 应恰好 1 次(修复前:主 loop + promptHooks + /model 重建"
                                + " 重注册 TaskTool 各读一遍)"),
                () -> assertEquals(1, shared.sessionStartCalls(),
                        "/model 重建主 loop / 多次输入后 SessionStart 仍应恰好 1 次"));
    }

    /**
     * 实例级幂等:同一 Hooks 实例被多次(含并发)调用 sessionStart,真正触发仍只有一次。
     * 这是 /model 重建、TUI 每次输入新建 loop、子代理复用同一实例都不会重复 fire 的硬保证。
     */
    @Test
    void sessionStartIsIdempotentPerInstance() throws Exception {
        // 串行多次调用
        for (int i = 0; i < 5; i++) {
            shared.sessionStart("serial-" + i);
        }
        // 并发多次调用(虚拟线程 + 有界 get,不 sleep)
        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        try {
            List<Callable<Void>> tasks = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                final int n = i;
                tasks.add(() -> {
                    shared.sessionStart("parallel-" + n);
                    return null;
                });
            }
            List<Future<Void>> futures = new ArrayList<>();
            for (Callable<Void> t : tasks) {
                futures.add(pool.submit(t));
            }
            for (Future<Void> f : futures) {
                f.get(10, TimeUnit.SECONDS);
            }
        } finally {
            pool.close();
        }

        assertEquals(1, shared.sessionStartCalls(),
                "同一会话实例无论被多少次/并发调用 sessionStart,触发都应恰好 1 次");
    }

    /** headless(-p) 顶层装配:一次 run() 也只 load 一次、只触发一次 SessionStart。 */
    @Test
    void headlessRunLoadsAndFiresExactlyOnce() throws Exception {
        int code = headlessRun();
        assertEquals(0, code, "-p 正常结束应返回 0");

        assertAll(
                () -> assertEquals(1, loadCount.get(),
                        "headless 顶层装配 Hooks.load(cwd) 应恰好 1 次(修复前:registerTaskTool 与 newLoop 各一次)"),
                () -> assertEquals(1, shared.sessionStartCalls(),
                        "headless 会话 SessionStart 应恰好触发 1 次"));
    }

    /**
     * 绿阶段补例(依赖新增的会话级重载):显式模拟一次会话的完整装配链——
     * 顶层 load 一次 → 主 loop → /model 重建(再 newLoop + 重注册 TaskTool) →
     * 多次用户输入 onUserPromptSubmit → 派发 3 个子代理。全程不新增 load、不重复 fire。
     *
     * <p>本例在红阶段无法编译(9 参 newLoop / 5 参 registerTaskTool / 7 参 SubAgents 尚不存在),
     * 故只在绿阶段加入,用来把"派发任意数量子代理"也纳入确定性断言。
     */
    @Test
    void fullAssemblyWithRebuildAndSubagentsSharesOneInstance() throws Exception {
        dev.jclaudecode.tool.Hooks sessionHooks = dev.jclaudecode.tool.Hooks.load(dir);
        assertEquals(1, loadCount.get(), "顶层装配只 load 一次");

        ToolRegistry tools = tools();
        PermissionGate gate = PermissionGate.defaults();
        ChatProvider p = provider("Test", "m");
        // 主 loop(会话级 9 参重载):复用实例、触发一次 SessionStart
        AgentLoop main = Cli.newLoop(p, tools, gate, Approver.alwaysAllow(), session(), dir,
                ToolObserver.noop(), "system", sessionHooks);
        assertNotNull(main);
        assertEquals(1, shared.sessionStartCalls(), "主 loop 触发一次");

        // registerTaskTool(会话级 5 参重载):SubAgents 复用实例,不 load
        Cli.registerTaskTool(tools, gate, dir, p, sessionHooks);

        // /model 重建:再次 newLoop + 重注册 TaskTool(与 Cli:1314/1316 同款),一律复用实例
        Cli.newLoop(p, tools, gate, Approver.alwaysAllow(), session(), dir,
                ToolObserver.noop(), "system", sessionHooks);
        Cli.registerTaskTool(tools, gate, dir, p, sessionHooks);

        // 多次用户输入:UserPromptSubmit 直接用共享实例,不 load
        for (int i = 0; i < 4; i++) {
            sessionHooks.onUserPromptSubmit("输入" + i);
        }

        // 派发 3 个子代理:SubAgents 7 参共享构造,每个子 loop 走注入构造(不 load、不 fire)
        SubAgents sub = new SubAgents(() -> p, () -> null, gate, dir, dir.resolve(".jcc"),
                dev.jclaudecode.llm.Providers::fromEnv, sessionHooks);
        for (int i = 0; i < 3; i++) {
            sub.run("explore", "子任务" + i);
        }

        assertAll(
                () -> assertEquals(1, loadCount.get(),
                        "重建 loop / 多次输入 / 3 个子代理后 Hooks.load 仍应恰好 1 次"),
                () -> assertEquals(1, shared.sessionStartCalls(),
                        "重建 loop / 多次输入 / 3 个子代理后 SessionStart 仍应恰好 1 次"));
    }

    /** 绿阶段补例:并发重建 + 并发派发子代理,共享实例在竞争下仍只 load 一次、只 fire 一次。 */
    @Test
    void concurrentRebuildAndSubagentsStillShareOneInstance() throws Exception {
        dev.jclaudecode.tool.Hooks sessionHooks = dev.jclaudecode.tool.Hooks.load(dir);
        ToolRegistry tools = tools();
        PermissionGate gate = PermissionGate.defaults();
        ChatProvider p = provider("Test", "m");
        Cli.newLoop(p, tools, gate, Approver.alwaysAllow(), session(), dir,
                ToolObserver.noop(), "system", sessionHooks);
        Cli.registerTaskTool(tools, gate, dir, p, sessionHooks);

        SubAgents sub = new SubAgents(() -> p, () -> null, gate, dir, dir.resolve(".jcc"),
                dev.jclaudecode.llm.Providers::fromEnv, sessionHooks);
        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        try {
            List<Callable<Void>> tasks = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                tasks.add(() -> {
                    // 模拟 /model 重建:再建一次 loop(幂等 fire、不 load)
                    Cli.newLoop(p, tools, gate, Approver.alwaysAllow(), session(), dir,
                            ToolObserver.noop(), "system", sessionHooks);
                    return null;
                });
                tasks.add(() -> {
                    sub.run("explore", "并发子任务");
                    return null;
                });
            }
            List<Future<Void>> futures = new ArrayList<>();
            for (Callable<Void> t : tasks) {
                futures.add(pool.submit(t));
            }
            for (Future<Void> f : futures) {
                f.get(10, TimeUnit.SECONDS);
            }
        } finally {
            pool.close();
        }

        assertAll(
                () -> assertEquals(1, loadCount.get(), "并发重建/派发后 Hooks.load 仍恰好 1 次"),
                () -> assertEquals(1, shared.sessionStartCalls(), "并发重建/派发后 SessionStart 仍恰好 1 次"));
    }
}
