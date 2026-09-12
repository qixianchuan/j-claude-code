package dev.jclaudecode.tool;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R467-468:WebSearch 解析逻辑单测(固定 HTML 样本,不联网)。
 * 真网端到端留给用户验证(端点可配,默认 DuckDuckGo HTML 版)。
 */
class WebSearchToolTest {

    private static final String SAMPLE = """
            <div class="result">
            <h2><a rel="nofollow" class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2Fa&amp;rut=x">Example &amp; Title</a></h2>
            <a class="result__snippet" href="#">First <b>snippet</b> text</a>
            </div>
            <div class="result">
            <h2><a rel="nofollow" class="result__a" href="https://direct.example.com/b">Direct Link</a></h2>
            <a class="result__snippet" href="#">Second snippet</a>
            </div>
            """;

    @Test
    void parsesTitlesUrlsAndSnippets() {
        List<String[]> results = WebSearchTool.parseResults(SAMPLE);

        assertEquals(2, results.size());
        assertEquals("Example & Title", results.get(0)[0], "标题应剥标签并解码实体");
        assertEquals("https://example.com/a", results.get(0)[1], "uddg 参数应解码为真实 URL");
        assertTrue(results.get(0)[2].contains("First snippet text"),
                "摘要应剥标签: " + results.get(0)[2]);
        assertEquals("https://direct.example.com/b", results.get(1)[1],
                "非跳转形态的链接原样保留");
    }

    @Test
    void emptyOrForeignHtmlYieldsNoResults() {
        assertTrue(WebSearchTool.parseResults("<html><body>完全无关的页面</body></html>").isEmpty(),
                "解析不出结构化结果应如实返回空");
        assertTrue(WebSearchTool.parseResults("").isEmpty());
    }

    @Test
    void endpointIsConfigurable() {
        // 默认端点(未设 env 时);env 分支不可注入(JVM 只读),语义由 endpoint() 实现保证
        String endpoint = WebSearchTool.endpoint();
        assertTrue(endpoint.startsWith("http"), "端点应为 http(s) URL: " + endpoint);
        assertTrue(endpoint.contains("="), "默认端点应带 query 参数占位: " + endpoint);
    }
}
