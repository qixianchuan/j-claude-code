package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * RepoMapTool 行为测试(notes/215 G32,round 279 建;2026-10-04 补预算用例):
 * 工具已注册进分发链(Cli L273)但此前零测试。钉住 Grep 近似语义与目录排除规则。
 *
 * <p><b>关于 max_tokens:用例为什么从"钉偏差"翻转成"钉规格"</b>。原用例
 * {@code maxTokensParamIsDeclaredButNotEnforced} 断言"传 max_tokens 不影响输出",
 * 是刻意钉住当时的已知偏差(notes/215 D1:防"测试改规格")。但 FR-15 明确要求 RepoMap
 * 带 token 预算(工程记录 FR-15 行),schema 也向模型承诺了"超出则截断" —— 偏差本身
 * 成了**待兑现的契约**,而不是可以长期钉住的现状。本次实现该预算并把用例翻转为
 * 正向断言:规格变更在前、测试随之后,不是"改测试迁就实现"。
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

    /** 造一个含 {@code symbols} 个方法的 Java 文件(符号量足以观察预算截断)。 */
    private void writeJava(String name, int symbols) throws Exception {
        StringBuilder sb = new StringBuilder("public class ").append(name).append(" {\n");
        for (int i = 0; i < symbols; i++) {
            sb.append("    public void method").append(i).append("() {\n    }\n");
        }
        sb.append("}\n");
        Files.writeString(dir.resolve(name + ".java"), sb.toString());
    }

    /** 统计输出里的文件头行数(形如 {@code Xxx.java:});用于断言截断粒度是"整文件"。 */
    private static int countFileHeaders(String text) {
        Matcher m = Pattern.compile("(?m)^\\S+\\.java:$").matcher(text);
        int n = 0;
        while (m.find()) {
            n++;
        }
        return n;
    }

    private static ObjectNode inputWithMaxTokens(long value) {
        return JsonNodeFactory.instance.objectNode().put("max_tokens", value);
    }

    @Test
    void maxTokensBudgetTruncatesAtFileBoundary() throws Exception {
        writeJava("Alpha", 3);
        writeJava("Beta", 3);
        writeJava("Gamma", 3);

        ToolContext ctx = new ToolContext(dir, new FileStateCache());
        ObjectNode input = JsonNodeFactory.instance.objectNode();
        input.put("path", ".");
        input.put("max_tokens", 1);

        String text = new RepoMapTool().invoke(ctx, input).content();

        assertTrue(text.contains("max_tokens 预算 1 已用尽"),
                "超预算必须显式标注(否则模型不知道内容被截断): " + text);
        assertEquals(1, countFileHeaders(text),
                "截断粒度是整文件,预算只够放行第一个文件(顺序按修改时间,不假设哪个): " + text);
    }

    @Test
    void firstFileBlockIsAlwaysKeptEvenWhenBudgetIsTiny() throws Exception {
        // 首个文件块无条件保留:本工具的核心用途是"知道去哪找",空输出等于没干活
        writeJava("Only", 2);

        ToolContext ctx = new ToolContext(dir, new FileStateCache());
        ObjectNode input = JsonNodeFactory.instance.objectNode();
        input.put("path", ".");
        input.put("max_tokens", 1);

        String text = new RepoMapTool().invoke(ctx, input).content();

        assertEquals(1, countFileHeaders(text), "首个文件块必须保留: " + text);
        assertTrue(text.contains("Only.java"), "应仍能看到唯一的文件: " + text);
    }

    @Test
    void defaultBudgetLeavesSmallRepoIntact() throws Exception {
        writeJava("Small", 2);

        String text = new RepoMapTool().invoke(
                new ToolContext(dir, new FileStateCache()),
                JsonNodeFactory.instance.objectNode()).content();

        assertTrue(text.contains("Small.java"), "默认预算下小仓库应完整输出: " + text);
        assertFalse(text.contains("max_tokens 预算"), "默认预算不该触发截断: " + text);
    }

    @Test
    void resolveMaxTokensFallsBackToDefaultOnMissingOrInvalidInput() {
        int fallback = RepoMapTool.DEFAULT_MAX_TOKENS;
        assertEquals(fallback, RepoMapTool.resolveMaxTokens(null), "null 入参用默认");
        assertEquals(fallback, RepoMapTool.resolveMaxTokens(JsonNodeFactory.instance.objectNode()),
                "缺字段用默认");
        assertEquals(fallback, RepoMapTool.resolveMaxTokens(inputWithMaxTokens(0)), "0 用默认");
        assertEquals(fallback, RepoMapTool.resolveMaxTokens(inputWithMaxTokens(-5)), "负数用默认");
        assertEquals(fallback, RepoMapTool.resolveMaxTokens(
                        JsonNodeFactory.instance.objectNode().put("max_tokens", "2048")),
                "字符串不是整数,按默认处理(不为模型的口头约定买单)");
    }

    @Test
    void resolveMaxTokensClampsToLimitAndKeepsValidValue() {
        assertEquals(RepoMapTool.MAX_TOKENS_LIMIT,
                RepoMapTool.resolveMaxTokens(inputWithMaxTokens(999_999)),
                "超上限夹到上限,防模型把整仓塞进上下文");
        assertEquals(2048, RepoMapTool.resolveMaxTokens(inputWithMaxTokens(2048)), "正常值原样采用");
    }

    @Test
    void specDeclaresSameRangeAsConstants() {
        // 锁跨方法不变量:schema 是模型唯一能看到的契约。描述里的默认值/上限与实现常量
        // 一旦漂移,模型会按错的数字调参,且这种漂移不会让任何其它用例变红。
        String desc = new RepoMapTool().spec().parameters()
                .path("properties").path("max_tokens").path("description").asText();

        assertTrue(desc.contains(String.valueOf(RepoMapTool.DEFAULT_MAX_TOKENS)),
                "schema 应写明默认预算 " + RepoMapTool.DEFAULT_MAX_TOKENS + ": " + desc);
        assertTrue(desc.contains(String.valueOf(RepoMapTool.MAX_TOKENS_LIMIT)),
                "schema 应写明上限 " + RepoMapTool.MAX_TOKENS_LIMIT + ": " + desc);
    }

    @Test
    void nonexistentDirThrowsToolException() {
        assertThrows(ToolException.class, () -> run("no/such/dir"), "目录不存在应抛 ToolException");
    }
}
