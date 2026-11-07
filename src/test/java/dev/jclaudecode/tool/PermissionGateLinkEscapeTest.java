package dev.jclaudecode.tool;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 只读命令豁免的<b>链接越界</b>回归测试(审查批次 4 严重 1)。
 *
 * <p>背景:{@link PermissionGate#referencesSensitivePath(String)} 是纯词法检查 ——
 * 绝对路径、{@code ~}、{@code ..}、{@code .ssh} 等敏感名命中即降级询问。但
 * {@code cat link} 这条命令里没有任何可疑字面量,而 {@code link} 可以是工作区内的
 * 符号链接/junction,实际指向工作区外的密钥文件。修复前这条命令会以"只读"为由
 * 免确认放行,于是模型能直接把工作区外的内容读进上下文。
 *
 * <p>修复:{@link PermissionGate#isReadOnlyCommand(String, Path)} 在词法检查之后追加
 * {@link PermissionGate#referencesPathOutsideCwd} —— 对确实存在于磁盘上的参数做一次真实
 * 路径解析,越界即降级询问。
 *
 * <p><b>为什么本测试在本机能真正执行</b>:Windows 上 {@code Files.createSymbolicLink}
 * 需要开发者模式或提权(未开时 {@link PathSafetyTest#symlinkInsideCwdIsRejected} 因此常年跳过),
 * 但<b>目录 junction 不需要任何特权</b> —— 用 {@code mklink /J} 即可创建,且同样会被
 * {@link Path#toRealPath()} 解析出真实位置。因此本测试走 junction 路径,在这类机器上
 * 也能覆盖到链接越界,而不是"又一个恒跳过的测试"。
 */
class PermissionGateLinkEscapeTest {

    @TempDir
    Path base;

    /** 工作区外的"密钥"文件,内容不进上下文即视为防线生效。 */
    private Path outsideSecret() throws IOException {
        Path outside = base.resolve("outside");
        Files.createDirectories(outside);
        Path secret = outside.resolve("id_rsa");
        Files.writeString(secret, "PRIVATE KEY", StandardCharsets.UTF_8);
        return secret;
    }

    /**
     * 在工作区内造一个指向 {@code outsideDir} 的目录链接。
     *
     * <p>Windows 走 junction(免特权),其它平台走符号链接。两者都无法创建时
     * <b>fail 而非 skip</b> —— 平台适配失败属于测试自身缺陷,静默跳过会让这条
     * 安全回归防线彻底消失(参见 {@link PathSafetyTest} 的教训)。
     */
    private Path linkInside(Path cwd, Path outsideDir) throws Exception {
        Path link = cwd.resolve("link");
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        if (windows) {
            Process p = new ProcessBuilder("cmd", "/c", "mklink", "/J",
                    link.toAbsolutePath().toString(), outsideDir.toAbsolutePath().toString())
                    .redirectErrorStream(true)
                    .start();
            int rc = p.waitFor();
            assertEquals(0, rc, "mklink /J 创建 junction 失败(本测试无法在当前环境验证链接越界)");
            return link;
        }
        Files.createSymbolicLink(link, outsideDir);
        return link;
    }

    @Test
    void readOnlyCommandViaLinkOutsideCwdIsNotExempt() throws Exception {
        Path cwd = Files.createDirectories(base.resolve("proj"));
        Path outsideDir = base.resolve("outside");
        Files.createDirectories(outsideDir);
        Files.writeString(outsideDir.resolve("id_rsa"), "PRIVATE KEY", StandardCharsets.UTF_8);
        Path link = linkInside(cwd, outsideDir);

        // 修复前:无敏感字面量 → 词法检查放行 → 免确认 → 密钥进上下文
        String cmd = "cat " + link.getFileName() + "/id_rsa";
        assertFalse(PermissionGate.isReadOnlyCommand(cmd, cwd),
                "经链接指向工作区外的只读命令不得免确认放行: " + cmd);
    }

    @Test
    void readOnlyCommandViaAbsoluteOutsidePathIsNotExempt() throws Exception {
        Path cwd = Files.createDirectories(base.resolve("proj"));
        Path secret = outsideSecret();

        assertFalse(PermissionGate.isReadOnlyCommand("cat " + secret, cwd),
                "工作区外的绝对路径不得免确认放行");
    }

    @Test
    void legitReadOnlyCommandsStayExempt() throws Exception {
        Path cwd = Files.createDirectories(base.resolve("proj"));
        Files.writeString(cwd.resolve("README.md"), "# hi", StandardCharsets.UTF_8);

        // 回归护栏:修复不能把正常只读命令一起拒掉(否则每次 ls 都要人确认)
        for (String cmd : List.of("ls -la", "ls", "git status", "git rev-parse HEAD",
                "cat README.md", "pwd", "wc -l README.md")) {
            assertTrue(PermissionGate.isReadOnlyCommand(cmd, cwd),
                    "合法只读命令应保持免确认: " + cmd);
        }
    }

    @Test
    void cwdNullKeepsLegacyLexicalBehaviour() {
        // null cwd = 不做文件系统解析(既有调用方语义),链接无从判定,只走词法
        Assumptions.assumeFalse(PermissionGate.isReadOnlyCommand("ls -la") == false,
                "词法判定本身异常");
        assertTrue(PermissionGate.isReadOnlyCommand("ls -la"),
                "cwd 为 null 时应退化为纯词法判定");
        assertFalse(PermissionGate.isReadOnlyCommand("cat /etc/passwd"),
                "词法判定仍须拦下显式的敏感路径");
    }

    @Test
    void gateAsksInsteadOfAllowingForLinkEscape() throws Exception {
        Path cwd = Files.createDirectories(base.resolve("proj"));
        Path outsideDir = base.resolve("outside");
        Files.createDirectories(outsideDir);
        Files.writeString(outsideDir.resolve("secret.txt"), "s3cret", StandardCharsets.UTF_8);
        Path link = linkInside(cwd, outsideDir);

        PermissionGate gate = new PermissionGate(List.of(), List.of());
        PermissionGate.Verdict v = gate.check("Bash", "cat " + link.getFileName() + "/secret.txt",
                false, true, cwd);
        assertEquals(PermissionGate.Verdict.ASK, v,
                "链接越界的只读命令必须降级为需询问,而不是 ALLOWED");
    }

    @Test
    void planModeAlsoAsksForLinkEscape() throws Exception {
        Path cwd = Files.createDirectories(base.resolve("proj"));
        Path outsideDir = base.resolve("outside");
        Files.createDirectories(outsideDir);
        Files.writeString(outsideDir.resolve("secret.txt"), "s3cret", StandardCharsets.UTF_8);
        Path link = linkInside(cwd, outsideDir);

        PermissionGate gate = new PermissionGate(List.of(), List.of());
        gate.setPlanMode(true);
        // plan 模式对越界只读命令应拒绝("规划不落盘"边界不被链接绕过)
        PermissionGate.Verdict v = gate.check("Bash", "cat " + link.getFileName() + "/secret.txt",
                false, true, cwd);
        assertEquals(PermissionGate.Verdict.DENIED, v,
                "plan 模式下的链接越界只读命令应被拒绝");
    }

    /**
     * R548(P1):路径藏在<b>选项的值</b>里时不得免确认。
     *
     * <p><b>守的是什么</b>:两道防线的判据都是"按空白切出的 token",而
     * {@code --from-file=<路径>} 这种写法里 token 以 {@code -} 开头 ——
     * 词法检查({@link PermissionGate#referencesSensitivePath})看不到 {@code ../} 与 {@code /},
     * 文件系统补集({@link PermissionGate#referencesPathOutsideCwd})更是直接
     * {@code token.charAt(0) == '-' → continue} 整条跳过。于是两道防线<b>同时</b>失效,
     * 模型可用 {@code grep --file=<区外文件> <cwd内文件>} 免确认把工作区外内容读进上下文,
     * 绕过 {@code Read} 工具的 PathSafety 与越界询问。
     *
     * <p>实测(修复前)这四种形态全部被判只读:{@code diff --from-file=…}、
     * {@code grep --file=…}、以及经 junction 的版本。修复后一律降级为需确认。
     */
    @Test
    void pathEmbeddedInOptionValueIsNotExempt() throws Exception {
        Path cwd = Files.createDirectories(base.resolve("proj"));
        Path outsideDir = base.resolve("outside");
        Files.createDirectories(outsideDir);
        // 普通文件名(不触发敏感段黑名单)—— 只靠"越界"这一条判据来拦
        Files.writeString(outsideDir.resolve("notes.txt"), "OUTSIDE", StandardCharsets.UTF_8);
        Files.writeString(cwd.resolve("package.json"), "{}", StandardCharsets.UTF_8);
        Path link = linkInside(cwd, outsideDir);

        for (String cmd : List.of(
                // 上跳,无敏感字面
                "diff --from-file=../outside/notes.txt package.json",
                // 绝对路径(非敏感名)
                "diff --from-file=/etc/hosts package.json",
                // grep 的 --file 接收"模式文件",同样能把内容读出来
                "grep --file=../outside/notes.txt package.json",
                // 长短选项的另一种写法
                "diff --to-file=../outside/notes.txt package.json",
                // 经 junction(junction 指向区外)
                "diff --from-file=" + link.getFileName() + "/notes.txt package.json",
                "grep --file=" + link.getFileName() + "/notes.txt package.json")) {
            assertFalse(PermissionGate.isReadOnlyCommand(cmd, cwd),
                    "选项内嵌的越界路径不得免确认放行: " + cmd);
        }
    }

    /**
     * R548 回归护栏:剥离选项值不能把正常只读命令误伤。
     *
     * <p>风险点是"短选项粘连值"的启发式 —— {@code -la}、{@code -n5} 这类合法开关
     * 一旦被错当成路径就会让 {@code ls -la} 每次都要人确认,体验直接崩。这里把
     * 全仓依赖的高频形态一次性钉住。
     */
    @Test
    void optionValueSplittingDoesNotBreakLegitReadOnlyCommands() throws Exception {
        Path cwd = Files.createDirectories(base.resolve("proj"));
        Files.writeString(cwd.resolve("README.md"), "# hi", StandardCharsets.UTF_8);

        for (String cmd : List.of(
                "ls -la", "ls -al", "ls --all",
                "head -n20 README.md", "head --lines=20 README.md",
                "tail -n 5 README.md",
                "wc -l README.md",
                "grep -n TODO README.md",
                "diff README.md README.md",
                "cat README.md",
                "git status", "git diff --stat")) {
            assertTrue(PermissionGate.isReadOnlyCommand(cmd, cwd),
                    "剥离选项值不得误伤合法只读命令: " + cmd);
        }
    }
}
