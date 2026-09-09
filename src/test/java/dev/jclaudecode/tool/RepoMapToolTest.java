package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * RepoMapTool 行为测试(notes/215 G32,round 279):
 * 工具已注册进分发链(Cli L273)但此前零测试。钉住 Grep 近似语义与已知偏差
 * (max_tokens 声明未实现——测试钉现状而非理想规格,防"测试改规格",notes/215 D1)。
 */
class RepoMapToolTest {

    @TempDir
    Path dir;

    private ToolResult run(String path) throws Exception {
        RepoMapTool tool = new RepoMapTool();
        ToolContext ctx = new ToolContext(dir, new FileStateCache());
        ObjectNode input = JsonNodeFactory.instance.objectNode();
        if (path != null) {
            input.put("path", path);
        }
        return tool.invoke(ctx, input);
    }

    @Test
    void emptyDirReportsNoJavaFiles() throws Exception {
        ToolResult result = run(null);
        assertTrue(result.content().contains("未找到 Java 文件"), "空目录应明确提示: " + result.content());
    }

    @Test
    void extractsClassAndMethodSignaturesWithLineNumbers() throws Exception {
        Path java = dir.resolve("Sample.java");
        Files.writeString(java, """
                package demo;

                public class Sample {
                    private int n;

                    public int getN() {
                        return n;
                    }
                }
                """);

        ToolResult result = run(null);

        String text = result.content();
        assertTrue(text.contains("Sample.java:"), "应含文件名标头: " + text);
        assertTrue(text.contains("L3:"), "类定义应带行号 L3: " + text);
        assertTrue(text.contains("class Sample"), "应含类签名: " + text);
        assertTrue(text.contains("getN()"), "应含方法签名: " + text);
        assertFalse(text.contains("return n"), "不应含函数体(FR-15 省略函数体): " + text);
    }

    @Test
    void skipsTargetAndGitDirectories() throws Exception {
        Path target = dir.resolve("target");
        Files.createDirectories(target);
        Files.writeString(target.resolve("Gen.java"), "class Gen {\n}");
        Files.writeString(dir.resolve("Real.java"), "class Real {\n}");

        ToolResult result = run(null);

        assertTrue(result.content().contains("Real.java"), "应含普通目录文件: " + result.content());
        assertFalse(result.content().contains("Gen"), "target/ 应被跳过: " + result.content());
    }

    @Test
    void maxTokensParamIsDeclaredButNotEnforced() throws Exception {
        // 已知偏差钉住(notes/215 D1):max_tokens 当前不参与计算,由 MAX_SYMBOLS+Truncate 兜底
        Path java = dir.resolve("Small.java");
        Files.writeString(java, "class Small {\n    void go() {\n}\n}\n");

        ObjectNode input = JsonNodeFactory.instance.objectNode();
        input.put("path", ".");
        input.put("max_tokens", 1);
        ToolContext ctx = new ToolContext(dir, new FileStateCache());

        ToolResult result = new RepoMapTool().invoke(ctx, input);

        assertTrue(result.content().contains("Small"), "max_tokens=1 不应影响当前输出(钉现状): " + result.content());
    }

    @Test
    void nonexistentDirThrowsToolException() {
        assertThrows(ToolException.class, () -> run("no/such/dir"), "目录不存在应抛 ToolException");
    }
}
