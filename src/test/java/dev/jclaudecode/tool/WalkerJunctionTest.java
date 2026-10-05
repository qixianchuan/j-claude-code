package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * R521(notes/430):walker 的 junction / 符号链接越界防护回归。
 *
 * <p>round 490 给 Grep/Glob 加的 {@code !Files.isSymbolicLink} 防不住 Windows junction
 * —— 实测 {@code Files.walk} 默认下钻 junction,而 {@code isSymbolicLink} 对 junction
 * 返回 false。cwd 内一个指向区外目录的 junction 会让只读 walker 把区外文件读出来,
 * 免确认喂给模型。本组测试构造"区外机密 + cwd 内链接"的最小现场,三个 walker
 * (Grep/Glob/RepoMap)都必须当作看不见。
 */
class WalkerJunctionTest {

    private final ObjectMapper mapper = new ObjectMapper();

    /** junction 链接路径(测试自建;收尾先删链接本身,防止 @TempDir 清理穿过它)。 */
    private Path link;

    @AfterEach
    void removeLink() throws IOException {
        if (link != null) {
            Files.deleteIfExists(link);
        }
    }

    /**
     * Windows junction:cwd/link → 区外 vault。三个 walker 均不得看到 vault 内容。
     * mklink 是 cmd 内建命令(无独立 exe),必须经 cmd /c 调;junction 不需要管理员权限。
     */
    @Test
    @EnabledOnOs(OS.WINDOWS)
    void windowsJunctionSubtreeIsInvisibleToWalkers(@TempDir Path tmp) throws Exception {
        Path cwd = Files.createDirectories(tmp.resolve("proj"));
        Path vault = Files.createDirectories(tmp.resolve("vault"));
        Files.writeString(cwd.resolve("normal.txt"), "safe-content\n");
        Files.writeString(cwd.resolve("Sample.java"), "class Sample { int ok; }\n");
        Files.writeString(vault.resolve("leak.txt"), "JUNCTION_SECRET_7842\n");
        Files.writeString(vault.resolve("Leak.java"), "class LeakX { int secret; }\n");

        link = cwd.resolve("link");
        Process mklink = new ProcessBuilder("cmd.exe", "/c", "mklink", "/J",
                link.toString(), vault.toString())
                .redirectErrorStream(true).inheritIO().start();
        assumeTrue(mklink.waitFor() == 0, "mklink /J 不可用,跳过(非管理员也允许建 junction,理论上不会走到)");
        assumeTrue(Files.isDirectory(link), "junction 建立失败");

        ToolContext ctx = new ToolContext(cwd);

        // Glob:模式 ** 匹配所有文件(注:Java glob 的 **/* 只匹配至少一层子目录的文件,
        // 根层文件不命中,故这里用 **);不得列出 leak(路径形如 link/leak.txt)
        ObjectNode globInput = mapper.createObjectNode().put("pattern", "**");
        String globOut = new GlobTool().invoke(ctx, globInput).content();
        assertTrue(globOut.contains("normal.txt"), "区内文件应正常命中: " + globOut);
        assertFalse(globOut.contains("leak"), "junction 指向的区外文件不得被 Glob 列出: " + globOut);

        // Grep:机密内容不得经 junction 被读到(pattern 与内容刻意不同词,
        // 避免"无匹配"提示回显 pattern 本身造成断言误判)
        ObjectNode grepInput = mapper.createObjectNode().put("pattern", "needle");
        String grepOut = new GrepTool().invoke(ctx, grepInput).content();
        assertFalse(grepOut.contains("JUNCTION_SECRET_BODY"),
                "junction 指向的区外文件内容不得被 Grep 读到: " + grepOut);
        assertTrue(grepOut.contains("无匹配"), "应报告无匹配: " + grepOut);

        // RepoMap:区外 Java 文件的符号不得出现在结构图里
        ObjectNode repoInput = mapper.createObjectNode().put("path", ".");
        String repoOut = new RepoMapTool().invoke(ctx, repoInput).content();
        assertFalse(repoOut.contains("LeakX"), "junction 内 Java 类不得进 RepoMap: " + repoOut);
        assertTrue(repoOut.contains("Sample"), "区内 Java 类应正常出现: " + repoOut);
    }

    /**
     * POSIX 符号<b>文件</b>:RepoMap 的 visitFile 会收到链接文件,读内容时穿过链接
     * —— R521 同轮补的 {@code attrs.isSymbolicLink()} 跳过;Grep/Glob 的 round 490
     * 过滤已覆盖此形态,这里一并回归。
     */
    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void posixSymlinkedFileIsInvisibleToWalkers(@TempDir Path tmp) throws Exception {
        Path cwd = Files.createDirectories(tmp.resolve("proj"));
        Path vault = Files.createDirectories(tmp.resolve("vault"));
        Files.writeString(cwd.resolve("Sample.java"), "class Sample { int ok; }\n");
        Path secretJava = vault.resolve("Leak.java");
        Files.writeString(secretJava, "class LeakX { int secret; }\n");
        Files.writeString(vault.resolve("leak.txt"), "SYMLINK_SECRET_7842\n");

        link = cwd.resolve("linked.java");
        Files.createSymbolicLink(link, secretJava);
        Path linkedTxt = cwd.resolve("linked.txt");
        Files.createSymbolicLink(linkedTxt, vault.resolve("leak.txt"));
        try {
            ToolContext ctx = new ToolContext(cwd);

            ObjectNode grepInput = mapper.createObjectNode().put("pattern", "needle");
            String grepOut = new GrepTool().invoke(ctx, grepInput).content();
            assertFalse(grepOut.contains("SYMLINK_SECRET_BODY"),
                    "符号链接指向的区外文件内容不得被 Grep 读到: " + grepOut);
            assertTrue(grepOut.contains("无匹配"), "应报告无匹配: " + grepOut);

            ObjectNode repoInput = mapper.createObjectNode().put("path", ".");
            String repoOut = new RepoMapTool().invoke(ctx, repoInput).content();
            assertFalse(repoOut.contains("LeakX"), "符号链接 Java 文件不得进 RepoMap: " + repoOut);
            assertTrue(repoOut.contains("Sample"), "区内 Java 类应正常出现: " + repoOut);
        } finally {
            Files.deleteIfExists(linkedTxt);
        }
    }
}
