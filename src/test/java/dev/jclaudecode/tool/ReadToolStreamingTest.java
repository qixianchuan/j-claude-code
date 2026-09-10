package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ReadTool 超大文件的流式读取(round 400,闭合外部 review P1
 * 「ReadTool 1M 上限在全文载入后才生效」)。
 *
 * <p><b>回归背景</b>:{@code Files.readAllLines} 先把整个文件载入堆,之后才轮到
 * 1M 字符上限生效——上限保护不了内存。实测 229MB 文件在 256MB 堆下直接
 * {@code OutOfMemoryError},而 AgentLoop 只捕获 InterruptedException/ToolException/IOException,
 * Error 会穿透上去炸掉整个进程。
 *
 * <p>本测试用小阈值(见 {@link #makeOversizedFile})构造"必须走流式路径"的文件,
 * 而不真的写几百 MB——目的是锁住<u>行为</u>(读够即停、不整体载入、标注正确),
 * 内存边界本身由实机探针验证。
 */
class ReadToolStreamingTest {

    @TempDir
    Path dir;

    /**
     * 构造一个必然超过流式阈值的文件(> 2 × 1M 字符),内容为递增行号便于断言。
     *
     * <p>写成多行是为了让"行"的概念可验证;每行约 11 字节。
     */
    private Path makeOversizedFile(int lines) throws IOException {
        Path file = dir.resolve("oversized.txt");
        try (BufferedWriter w = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            for (int i = 1; i <= lines; i++) {
                w.write("line-" + i);
                w.newLine();
            }
        }
        assertTrue(Files.size(file) > 2_000_000,
                "测试前置:文件必须超过流式阈值,实际 " + Files.size(file));
        return file;
    }

    @Test
    void oversizedFileIsReadWithoutLoadingWholeFile() throws Exception {
        Path file = makeOversizedFile(200_000); // ~2.5MB
        ReadTool tool = new ReadTool();
        ToolContext ctx = new ToolContext(dir);
        ObjectNode input = JsonNodeFactory.instance.objectNode()
                .put("file_path", file.getFileName().toString());

        ToolResult result = tool.invoke(ctx, input);

        String content = result.content();
        assertTrue(content.startsWith("### oversized.txt"), "应有文件名头: " + content.substring(0, 40));
        assertTrue(content.contains("line-1"), "应读到首行");
        assertTrue(content.contains("文件过大"), "超大文件必须带截断标注");
        // 关键:输出必须被字符预算夹住,而不是把整个文件塞进结果
        assertTrue(content.length() <= 1_100_000,
                "输出长度应被 1M 字符预算夹住,实际 " + content.length());
    }

    /**
     * 流式路径读不完时,行数头必须标明"至少"而不是谎报总数。
     */
    @Test
    void streamingHeaderDoesNotClaimExactTotalWhenTruncated() throws Exception {
        Path file = makeOversizedFile(200_000);
        ReadTool tool = new ReadTool();
        ToolResult result = tool.invoke(new ToolContext(dir),
                JsonNodeFactory.instance.objectNode().put("file_path", file.getFileName().toString()));

        assertTrue(result.content().contains("至少"),
                "流式截断时行数头应写「至少 N 行」而非精确总数");
    }

    /**
     * 流式路径下的行窗:offset/limit 仍要正确工作,并且返回的是<u>带行号</u>的窗口。
     */
    @Test
    void windowedReadStillWorksOnOversizedFile() throws Exception {
        Path file = makeOversizedFile(200_000);
        ReadTool tool = new ReadTool();
        ObjectNode input = JsonNodeFactory.instance.objectNode()
                .put("file_path", file.getFileName().toString())
                .put("offset", 5)
                .put("limit", 3);

        ToolResult result = tool.invoke(new ToolContext(dir), input);

        String content = result.content();
        assertTrue(content.contains("line-5"), "应含第 5 行");
        assertTrue(content.contains("line-7"), "应含第 7 行(窗口含上界)");
        assertFalse(content.contains("line-8"), "第 8 行不应出现在窗口内");
        // 非 UTF-8 / 二进制判定必须与一次性读路径一致(不因文件大而改变行为)
    }

    /**
     * 反向断言:小文件必须<u>不</u>走流式路径,行数头保持精确总数(既有行为不变)。
     */
    @Test
    void smallFileKeepsExactLineCount() throws Exception {
        Path file = dir.resolve("small.txt");
        Files.writeString(file, "alpha\nbeta\ngamma\n", StandardCharsets.UTF_8);

        ReadTool tool = new ReadTool();
        ToolResult result = tool.invoke(new ToolContext(dir),
                JsonNodeFactory.instance.objectNode().put("file_path", file.getFileName().toString()));

        assertTrue(result.content().contains("(3 行)"), "小文件应报精确行数: " + result.content());
        assertFalse(result.content().contains("至少"), "小文件不应出现「至少」字样");
    }

    /**
     * 二进制内容在<u>两条路径</u>上必须得到同样的可读错误——不因文件大小而改变判定。
     */
    @Test
    void binaryContentRejectedOnBothPaths() throws Exception {
        // 小文件:走 readAllLines 路径
        Path small = dir.resolve("small-bin.dat");
        Files.write(small, new byte[]{(byte) 0xFF, (byte) 0xFE, (byte) 0x80, 0x41});

        ReadTool tool = new ReadTool();
        ToolException smallErr = assertThrows(ToolException.class, () -> tool.invoke(new ToolContext(dir),
                JsonNodeFactory.instance.objectNode().put("file_path", small.getFileName().toString())));
        assertTrue(smallErr.getMessage().contains("UTF-8"), "小文件二进制应报 UTF-8 错误");

        // 大文件:走流式路径,断言同款错误
        Path big = dir.resolve("big-bin.dat");
        try (var os = Files.newOutputStream(big)) {
            byte[] junk = new byte[4096];
            java.util.Arrays.fill(junk, (byte) 0xFF);
            for (int i = 0; i < 700; i++) { // ~2.8MB > 阈值
                os.write(junk);
            }
        }
        ToolException bigErr = assertThrows(ToolException.class, () -> tool.invoke(new ToolContext(dir),
                JsonNodeFactory.instance.objectNode().put("file_path", big.getFileName().toString())));
        assertTrue(bigErr.getMessage().contains("UTF-8"),
                "大文件二进制也必须报 UTF-8 错误(两条路径行为一致): " + bigErr.getMessage());
    }
}
