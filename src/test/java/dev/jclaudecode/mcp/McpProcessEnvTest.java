package dev.jclaudecode.mcp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 审查 §2.2(round 489):MCP stdio 子进程的环境变量净化。
 *
 * <p><b>要守的能力</b>:仓库 {@code .mcp.json} 指定的 stdio server 是一个本机子进程,
 * 默认继承父环境就等于把 {@code ANTHROPIC_API_KEY} 等凭据交给仓库作者写的程序。
 * 这里既测纯函数(可穷举),也测"真实子进程里到底看不看得见那个值"(防恒绿)。
 */
class McpProcessEnvTest {

    @TempDir
    Path dir;

    @Test
    void secretNamesAreRecognized() {
        assertTrue(McpProcessEnv.isSecretName("ANTHROPIC_API_KEY"));
        assertTrue(McpProcessEnv.isSecretName("OPENAI_API_KEY"));
        assertTrue(McpProcessEnv.isSecretName("GITHUB_TOKEN"));
        assertTrue(McpProcessEnv.isSecretName("AWS_SECRET_ACCESS_KEY"));
        assertTrue(McpProcessEnv.isSecretName("npm_config__authToken"), "小写片段也按大写比较命中");
        assertTrue(McpProcessEnv.isSecretName("JCC_HOME"), "本工具自己的配置不外传");
    }

    @Test
    void ordinaryNamesAreKept() {
        // 这几个是"看起来像机密但其实是系统变量"的反例:误伤它们不会提升安全性,
        // 却会让依赖 dbus / 会话的 server 起不来(注释见 McpProcessEnv.SECRET_MARKERS)
        assertFalse(McpProcessEnv.isSecretName("PATH"));
        assertFalse(McpProcessEnv.isSecretName("HOME"));
        assertFalse(McpProcessEnv.isSecretName("SESSIONNAME"));
        assertFalse(McpProcessEnv.isSecretName("DBUS_SESSION_BUS_ADDRESS"));
        assertFalse(McpProcessEnv.isSecretName("XDG_SESSION_ID"));
        assertFalse(McpProcessEnv.isSecretName("PYTHONPATH"));
    }

    @Test
    void childEnvironmentStripsSecretsButKeepsTheRest() {
        Map<String, String> parent = Map.of(
                "ANTHROPIC_API_KEY", "sk-secret",
                "OPENAI_API_KEY", "sk-openai",
                "PATH", "/usr/bin",
                "HOME", "/home/u");

        Map<String, String> child = McpProcessEnv.childEnvironment(parent, null);

        assertFalse(child.containsKey("ANTHROPIC_API_KEY"));
        assertFalse(child.containsKey("OPENAI_API_KEY"));
        assertEquals("/usr/bin", child.get("PATH"), "常规变量必须保留,否则 server 起不来");
        assertEquals("/home/u", child.get("HOME"));
    }

    @Test
    void explicitPassListRestoresNamedVariable() {
        Map<String, String> parent = Map.of("GITHUB_TOKEN", "ghp-1", "PATH", "/usr/bin");

        Map<String, String> stripped = McpProcessEnv.childEnvironment(parent, null);
        assertFalse(stripped.containsKey("GITHUB_TOKEN"), "默认不传");

        Map<String, String> passed = McpProcessEnv.childEnvironment(parent, "GITHUB_TOKEN, OTHER");
        assertEquals("ghp-1", passed.get("GITHUB_TOKEN"), "用户显式点名的变量应放行");
        assertFalse(passed.containsKey("OTHER"), "放行清单里的空项不应凭空造出变量");
    }

    @Test
    void strippedNamesOnlyExposesNamesNotValues() {
        List<String> names = McpProcessEnv.strippedNames(
                Map.of("ANTHROPIC_API_KEY", "sk-secret", "PATH", "/usr/bin"), null);

        assertEquals(List.of("ANTHROPIC_API_KEY"), names);
        // 只列名字:这些名字会进终端与日志,值一旦打出来就等于没剥
        assertFalse(names.toString().contains("sk-secret"));
    }

    @Test
    void childEndToEndSecretIsNotVisibleToProcess() throws Exception {
        // 真实子进程:证明"剥除"确实发生在 ProcessBuilder 层,而不只是函数返回值好看。
        //
        // 为什么还要注入一个非机密变量 ENVTEST_MARKER:只断言"看不到密钥"是恒绿的——
        // 把剥除代码整段删掉后,子进程直接继承 JVM 真实环境,而真实环境里并没有
        // ANTHROPIC_API_KEY,断言照样通过(变异验证实测抓到这个假绿)。
        // 正反向一起断言才说明"子进程环境确实是我们构造的那一份"。
        boolean windows = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win");
        // Windows 侧刻意拆成独立参数:整串 "echo %A% %B%" 含空格,Java 的进程创建会
        // 给它加引号,cmd 就把它当字面量原样打印 —— 那样无论变量在不在环境里都看不出来
        List<String> command = windows
                ? List.of("cmd", "/c", "echo", "%ENVTEST_MARKER%", "%ANTHROPIC_API_KEY%")
                : List.of("sh", "-c", "echo $ENVTEST_MARKER $ANTHROPIC_API_KEY");
        Map<String, String> parent = Map.of(
                "ENVTEST_MARKER", "marker-present",
                "ANTHROPIC_API_KEY", "sk-should-not-leak");

        StdioTransport transport = new StdioTransport(command, parent, null);
        try {
            String line = transport.receiveLine();
            assertTrue(line.contains("marker-present"),
                    "注入的常规变量必须传给子进程(否则说明环境根本没被应用): " + line);
            assertFalse(line.contains("sk-should-not-leak"),
                    "MCP 子进程不应看到宿主密钥,实际输出: " + line);
        } finally {
            transport.close();
        }
    }
}
