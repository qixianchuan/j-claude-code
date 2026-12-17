package dev.jclaudecode;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 41 批：文档分层索引纪律。
 *
 * <p>docs 目录已有 490+ 份 md：当前权威层、迭代记录（快照）、专题笔记混在一起。
 * 本测试钉住 docs/README.md 这个统一入口：
 * - 所有相对 Markdown 链接目标必须存在（防止索引漂移）；
 * - 必须列出当前权威文档与专题目录；
 * - 根 README 必须能从文档导航进入该索引。
 */
class DocsIndexDisciplineTest {

    private static final Path ROOT = Path.of("").toAbsolutePath();
    private static final Path DOCS_INDEX = ROOT.resolve("docs").resolve("README.md");
    private static final Pattern LINK = Pattern.compile("\\[[^]]*]\\(([^)]+)\\)");

    @Test
    void docsIndexLinksResolveAndCoverAuthorityAndTopicLayers() throws IOException {
        assertTrue(Files.isRegularFile(DOCS_INDEX), "docs/README.md 必须存在");
        String index = Files.readString(DOCS_INDEX, StandardCharsets.UTF_8);

        List<String> missing = new ArrayList<>();
        int checked = 0;
        Matcher m = LINK.matcher(index);
        while (m.find()) {
            String target = m.group(1).strip();
            int hash = target.indexOf('#');
            if (hash >= 0) {
                target = target.substring(0, hash);
            }
            if (target.isEmpty() || target.startsWith("http://") || target.startsWith("https://")
                    || target.startsWith("mailto:")) {
                continue;
            }
            target = target.replace("%20", " ");
            Path resolved = DOCS_INDEX.getParent().resolve(target).normalize();
            checked++;
            if (!Files.exists(resolved)) {
                missing.add(target + " -> " + resolved);
            }
        }
        assertTrue(checked >= 8, "索引应至少包含 8 个相对链接，实际 " + checked);
        assertTrue(missing.isEmpty(), "docs/README.md 存在失效相对链接: " + missing);

        assertTrue(index.contains("OPEN-ITEMS.md"), "必须指向当前挂账单一来源");
        assertTrue(index.contains("srs.md") && index.contains("工程记录-迭代过程.md")
                && index.contains("开发指南.md"), "必须列出当前权威文档");
        assertTrue(index.contains("notes/") && index.contains("design/")
                && index.contains("plan/"), "必须列出专题目录");
        assertTrue(index.contains("旧报告正文不删") || index.contains("正文保留不删"),
                "必须写明旧报告快照保留规则");
    }

    @Test
    void rootReadmeLinksToDocsIndex() throws IOException {
        String readme = Files.readString(ROOT.resolve("README.md"), StandardCharsets.UTF_8);
        assertTrue(readme.contains("docs/README.md"),
                "README.md 文档导航应指向 docs/README.md 统一入口");
    }
}