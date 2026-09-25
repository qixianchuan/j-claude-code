package dev.jclaudecode.cli;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * parseArgs 纯函数测试(notes/33 D3):cli 覆盖率主力,覆盖全分支。
 * run() 只做消费,分派路径不可测(依赖 System.in/Provider),本类聚焦纯函数。
 */
class CliParseArgsTest {

    @Test
    void emptyArgsGivesDefaults() {
        Cli.CliConfig cfg = Cli.parseArgs(new String[0]);
        assertNotNull(cfg);
        assertNull(cfg.printPrompt(), "无 -p 时 printPrompt 为 null");
        assertFalse(cfg.bypass());
        assertFalse(cfg.planAtStartup());
        assertNull(cfg.resumeSession());
        assertNull(cfg.modelOverride());
        assertNull(cfg.systemPromptFile());
        assertFalse(cfg.help());
        assertNull(cfg.error());
    }

    @Test
    void nullArgsFails() {
        Cli.CliConfig cfg = Cli.parseArgs(null);
        assertNotNull(cfg.error(), "null 参数应返回错误");
    }

    @Test
    void printFlagCapturesFollowingTask() {
        Cli.CliConfig cfg = Cli.parseArgs(new String[]{"-p", "修这个 bug"});
        assertEquals("修这个 bug", cfg.printPrompt());
    }

    @Test
    void printLongFlagAloneThenNextArg() {
        Cli.CliConfig cfg = Cli.parseArgs(new String[]{"--print", "任务"});
        assertEquals("任务", cfg.printPrompt());
    }

    @Test
    void bypassFlag() {
        assertTrue(Cli.parseArgs(new String[]{"--dangerously-skip-permissions"}).bypass());
    }

    @Test
    void versionShortAndLong() {
        // -V/--version 分派信号(notes/197 D2):version=true 且不与 help 混淆
        assertTrue(Cli.parseArgs(new String[]{"-V"}).version());
        assertTrue(Cli.parseArgs(new String[]{"--version"}).version());
        assertFalse(Cli.parseArgs(new String[]{"--version"}).help(), "version 不应触发 help");
    }

    @Test
    void helpShortAndLong() {
        assertTrue(Cli.parseArgs(new String[]{"-h"}).help());
        assertTrue(Cli.parseArgs(new String[]{"--help"}).help());
    }

    @Test
    void resumeCapturesId() {
        Cli.CliConfig cfg = Cli.parseArgs(new String[]{"--resume", "abc123"});
        assertEquals("abc123", cfg.resumeSession());
    }

    @Test
    void planFlag() {
        assertTrue(Cli.parseArgs(new String[]{"--plan"}).planAtStartup());
    }

    @Test
    void modelFlagShortAndLong() {
        assertEquals("claude-sonnet-4-6", Cli.parseArgs(new String[]{"-m", "claude-sonnet-4-6"}).modelOverride());
        assertEquals("gpt-4o-mini", Cli.parseArgs(new String[]{"--model", "gpt-4o-mini"}).modelOverride());
    }

    @Test
    void modelMissingValueFails() {
        Cli.CliConfig cfg = Cli.parseArgs(new String[]{"--model"});
        assertNotNull(cfg.error());
        assertTrue(cfg.error().contains("--model"));
    }

    @Test
    void systemPromptCapturesFile() {
        assertEquals("p.txt", Cli.parseArgs(new String[]{"--system-prompt", "p.txt"}).systemPromptFile());
    }

    @Test
    void systemPromptMissingValueFails() {
        Cli.CliConfig cfg = Cli.parseArgs(new String[]{"--system-prompt"});
        assertNotNull(cfg.error());
    }

    @Test
    void unknownArgFails() {
        Cli.CliConfig cfg = Cli.parseArgs(new String[]{"--nope"});
        assertNotNull(cfg.error());
        assertTrue(cfg.error().contains("未知参数"));
    }

    @Test
    void combinedFlags() {
        Cli.CliConfig cfg = Cli.parseArgs(new String[]{
                "--dangerously-skip-permissions", "-p", "任务", "--model", "m1", "--plan"});
        assertTrue(cfg.bypass());
        assertEquals("任务", cfg.printPrompt());
        assertEquals("m1", cfg.modelOverride());
        assertTrue(cfg.planAtStartup());
    }

    @Test
    void resumeThenPrintOrder() {
        // 顺序敏感:先 --resume 吃下一个参数,再 -p 吃下一个
        Cli.CliConfig cfg = Cli.parseArgs(new String[]{"--resume", "id1", "-p", "任务"});
        assertEquals("id1", cfg.resumeSession());
        assertEquals("任务", cfg.printPrompt());
    }

    // ---- notes/333:--continue 与 --output-format ----

    @Test
    void continueFlagParsed() {
        assertTrue(Cli.parseArgs(new String[]{"--continue"}).continueLast());
        assertFalse(Cli.parseArgs(new String[]{}).continueLast(), "缺省不续跑");
        // 与 --resume 并存时以显式 id 为准(run 里 --resume 优先消费)
        assertEquals("id1", Cli.parseArgs(new String[]{"--resume", "id1", "--continue"}).resumeSession());
    }

    @Test
    void continueWithPrintIsRejected() {
        Cli.CliConfig cfg = Cli.parseArgs(new String[]{"--continue", "-p", "任务"});
        assertNotNull(cfg.error(), "--continue 与 -p 合流未实现,应明确拒绝而非静默选一条");
        assertTrue(cfg.error().contains("--continue"));
    }

    @Test
    void serveWithPrintIsRejected() {
        // --serve + -p 并存:run() 里 printPrompt 分支会在 serve 之前返回,
        // 服务根本起不来,只能静默当单次 headless 跑完退出。解析层就要拒绝。
        Cli.CliConfig cfg = Cli.parseArgs(new String[]{"--serve", "-p", "任务"});
        assertNotNull(cfg.error(), "--serve 与 -p 语义互斥,应明确拒绝而非静默跑头");
        assertTrue(cfg.error().contains("--serve"));
    }

    @Test
    void outputFormatParsedAndValidated() {
        assertEquals("text", Cli.parseArgs(new String[]{"-p", "t", "--output-format", "text"}).outputFormat());
        assertEquals("json", Cli.parseArgs(new String[]{"-p", "t", "--output-format", "json"}).outputFormat());
        assertEquals("stream-json",
                Cli.parseArgs(new String[]{"-p", "t", "--output-format", "stream-json"}).outputFormat());

        Cli.CliConfig bad = Cli.parseArgs(new String[]{"-p", "t", "--output-format", "yaml"});
        assertNotNull(bad.error());
        assertTrue(bad.error().contains("未知输出格式"));

        Cli.CliConfig missing = Cli.parseArgs(new String[]{"-p", "t", "--output-format"});
        assertNotNull(missing.error(), "缺值应立即报错而不是落到未知参数分支");

        Cli.CliConfig withoutPrint = Cli.parseArgs(new String[]{"--output-format", "json"});
        assertNotNull(withoutPrint.error(), "无 -p 时 --output-format 无意义");
    }

    @Test
    void jsonSchemaParsedAndScopedToHeadless() {
        assertEquals("s.json",
                Cli.parseArgs(new String[]{"-p", "t", "--json-schema", "s.json"}).jsonSchema());
        Cli.CliConfig missing = Cli.parseArgs(new String[]{"-p", "t", "--json-schema"});
        assertNotNull(missing.error());
        Cli.CliConfig withoutPrint = Cli.parseArgs(new String[]{"--json-schema", "s.json"});
        assertNotNull(withoutPrint.error(), "结构化输出只对无头模式有意义");
        assertNull(Cli.parseArgs(new String[]{"-p", "t"}).jsonSchema(), "缺省不约束");
    }

    @Test
    void modeCommandIsNotAFlag() {
        // 防呆:/mode 是会话内命令,不该被当成启动旗标吃掉
        assertNotNull(Cli.parseArgs(new String[]{"/mode"}).error());
    }

    @Test
    void resumeWithPrintRoutesToHeadless() {
        // R507(审查 §2.2):--resume <id> -p <任务> 必须走无头恢复 —— 此前 -p 被静默丢弃、
        // 落进交互 REPL;无 stdin 时退出码 0、零输出,CI 误判成功。
        assertEquals(Cli.ResumeMode.HEADLESS, Cli.resumeMode("abc", "任务"),
                "--resume + -p 应路由到无头恢复");
        assertEquals(Cli.ResumeMode.INTERACTIVE, Cli.resumeMode("abc", null),
                "只给 --resume 时进交互 REPL");
        assertNull(Cli.resumeMode(null, "任务"), "未指定 --resume 时不涉及该路径");

        Cli.CliConfig cfg = Cli.parseArgs(new String[]{"--resume", "abc", "-p", "任务"});
        assertNull(cfg.error(), "该组合应被接受: " + cfg.error());
        assertEquals("abc", cfg.resumeSession());
        assertEquals("任务", cfg.printPrompt());
    }
}
