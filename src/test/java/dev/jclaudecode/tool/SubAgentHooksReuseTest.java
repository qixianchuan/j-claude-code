package dev.jclaudecode.tool;

import dev.jclaudecode.TestProvider;
import dev.jclaudecode.cli.SubAgents;
import dev.jclaudecode.loop.AgentLoop;
import dev.jclaudecode.loop.Approver;
import dev.jclaudecode.session.Session;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 批次 6 §2.7「Hooks 外层注入」回归:一次用户会话里 SessionStart 恰好一次,
 * 子代理复用外层已加载的 Hooks,不再重复 Hooks.load。
 *
 * <p><b>怎么做到确定性观测</b>(不 sleep 赌时序):注入"始终返回同一个计数 Hooks 实例"
 * 的 load 工厂,主 loop、SubAgents、每个子 loop 拿到的都是<b>同一个实例</b>。于是
 * <ul>
 *   <li>{@code sessionStartCalls} 数的是构造期<b>同步</b>的入口调用 → 断言"恰好一次"
 *       (真正 hook 执行是 fire-and-forget 线程,数它才需要赌时序);</li>
 *   <li>{@code loadCount} 数的是 load 工厂<b>同步</b>调用 → 断言"派发前后不增长"。</li>
 * </ul>
 *
 * <p><b>纪律</b>:surefire 刻意不开并行、共用一个 fork JVM(与
 * {@code Cli.providerFactoryForTest} 同款),但仍在 {@code @AfterEach} 传 null 复原工厂,
 * 避免漏一份假工厂污染后续全部用例。
 */
class SubAgentHooksReuseTest {

    @TempDir
    Path dir;

    /** 注入式 starter:不真起进程,只同步计数(SessionStart 规则会调它)。 */
    static final class CountingStarter implements Hooks.ProcessStarter {
        final AtomicInteger calls = new AtomicInteger();

        @Override
        public Hooks.Result start(String command, String stdin) {
            calls.incrementAndGet();
            return new Hooks.Result(0, "", "");
        }
    }

    private Hooks sharedHooks;
    private CountingStarter starter;
    private final AtomicInteger loadCount = new AtomicInteger();

    @BeforeEach
    void setUp() {
        starter = new CountingStarter();
        // 只配一条 SessionStart 规则:让 sessionStart 不因"空规则"提前 return,计数才有意义
        SettingsManager.HookRule sessionStartRule = new SettingsManager.HookRule("", "echo started");
        sharedHooks = new Hooks(new SettingsManager.HooksSettings(
                new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>(),
                new ArrayList<>(), new ArrayList<>(List.of(sessionStartRule))),
                dir, starter);
        loadCount.set(0);
        Hooks.setLoaderForTest(cwd -> {
            loadCount.incrementAndGet();
            return sharedHooks;
        });
    }

    @AfterEach
    void tearDown() {
        Hooks.setLoaderForTest(null);
    }

    /** 内置 explore 角色 + 假 provider 的子代理运行时:每次 run = 派发一个子代理。 */
    private SubAgents newSubAgents() {
        TestProvider provider = new TestProvider(false);
        return new SubAgents(() -> provider, () -> null,
                PermissionGate.defaults(), dir, dir.resolve(".jcc"));
    }

    /** 主 loop:现有 public 构造器 → Hooks.load → 会话启动应恰好触发一次 SessionStart。 */
    private AgentLoop newMainLoop() {
        return new AgentLoop(new TestProvider(false), new ToolRegistry(),
                PermissionGate.defaults(), Approver.alwaysAllow(),
                Session.open(dir.resolve("main.jsonl")), dir, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS);
    }

    @Test
    void dispatchingSubagentsFiresSessionStartOnceAndDoesNotReload() throws Exception {
        assertNotNull(newMainLoop());
        assertEquals(1, sharedHooks.sessionStartCalls(),
                "主 AgentLoop 构造应触发一次 SessionStart");

        SubAgents sub = newSubAgents();
        int beforeLoad = loadCount.get();
        int beforeCalls = sharedHooks.sessionStartCalls();

        for (int i = 0; i < 3; i++) {
            sub.run("explore", "任务" + i);
        }

        assertEquals(beforeCalls, sharedHooks.sessionStartCalls(),
                "派发 3 个子代理后 SessionStart 仍应恰好 1 次(修复前每个子 loop 各自 load+fire)");
        assertEquals(beforeLoad, loadCount.get(),
                "派发 3 个子代理不得再触发 Hooks.load(修复前每个子 loop 各读一遍两层 settings.json)");
    }

    @Test
    void parallelSubagentsShareHooksWithoutReload() throws Exception {
        assertNotNull(newMainLoop());
        assertEquals(1, sharedHooks.sessionStartCalls());

        SubAgents sub = newSubAgents();
        int beforeLoad = loadCount.get();
        int beforeCalls = sharedHooks.sessionStartCalls();

        // 与 AgentLoopTaskParallelTest 同款并行语义:虚拟线程池真正并发派发,有界 get 不赌时序
        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        try {
            List<Callable<String>> tasks = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                final int n = i;
                tasks.add(() -> sub.run("explore", "并行任务" + n));
            }
            List<Future<String>> futures = new ArrayList<>();
            for (Callable<String> t : tasks) {
                futures.add(pool.submit(t));
            }
            for (Future<String> f : futures) {
                f.get(10, TimeUnit.SECONDS);
            }
        } finally {
            pool.close();
        }

        assertEquals(beforeCalls, sharedHooks.sessionStartCalls(),
                "并发派发 4 个子代理后 SessionStart 仍应恰好 1 次");
        assertEquals(beforeLoad, loadCount.get(),
                "并发派发 4 个子代理不得再触发 Hooks.load");
    }
}
