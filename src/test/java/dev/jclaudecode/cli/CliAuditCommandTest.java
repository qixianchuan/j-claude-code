package dev.jclaudecode.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R506:/audit 命令(双端共用纯函数)—— 最近 N 条(新→旧)、verdict 过滤、
 * 未知参数可读报错、缺文件友好提示、尾部限量读取。
 */
class CliAuditCommandTest {

    @TempDir
    Path dir;

    private static String entry(String tool, String target, String verdict) {
        return "{\"time\":\"2026-09-14T00:00:00Z\",\"tool\":\"" + tool
                + "\",\"target\":\"" + target + "\",\"verdict\":\"" + verdict + "\"}";
    }

    @Test
    void defaultListsRecent20NewestFirst() throws Exception {
        Path audit = dir.resolve("audit.jsonl");
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 25; i++) {
            sb.append(entry("Bash", "cmd-" + i, "ASK")).append('\n');
        }
        Files.writeString(audit, sb.toString());

        String out = Cli.handleAudit("", audit);

        assertTrue(out.contains("最近 20 条"), out);
        assertTrue(out.contains("cmd-25"), "最新条目应在列: " + out);
        assertFalse(out.contains("cmd-5"), "旧于 20 条的应被裁掉: " + out);
        assertTrue(out.indexOf("cmd-25") < out.indexOf("cmd-6"), "应按新→旧排列");
    }

    @Test
    void limitAndVerdictFilterAndBadArg() throws Exception {
        Path audit = dir.resolve("audit.jsonl");
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 30; i++) {
            sb.append(entry("Bash", "cmd-" + i, i % 2 == 0 ? "DENIED" : "ASK")).append('\n');
        }
        Files.writeString(audit, sb.toString());

        String limited = Cli.handleAudit("3", audit);
        assertTrue(limited.contains("最近 3 条"), limited);
        assertTrue(limited.contains("cmd-30"), limited);

        String denied = Cli.handleAudit("DENIED", audit);
        assertTrue(denied.contains("verdict=DENIED"), denied);
        assertTrue(denied.contains("cmd-30"), denied);
        assertFalse(denied.contains("cmd-29"), "ASK 条目应被过滤: " + denied);

        String combined = Cli.handleAudit("5 denied", audit);
        assertTrue(combined.contains("verdict=DENIED"), combined);

        String bad = Cli.handleAudit("oops", audit);
        assertTrue(bad.contains("无法识别的参数"), bad);
    }

    @Test
    void missingFileGetsFriendlyMessage() {
        String out = Cli.handleAudit("", dir.resolve("nope.jsonl"));
        assertTrue(out.contains("暂无审计日志"), out);
    }

    @Test
    void tailReadBoundsMemoryOnHugeFile() throws Exception {
        // 8000 条 ≈ 1.5MB,远超 512KB 尾部窗口:仍只返回最近条目,不整文件加载
        Path audit = dir.resolve("audit.jsonl");
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 8000; i++) {
            sb.append(entry("Bash", "cmd-" + i, "ASK")).append('\n');
        }
        Files.writeString(audit, sb.toString());

        String out = Cli.handleAudit("10", audit);
        assertTrue(out.contains("最近 10 条"), out);
        assertTrue(out.contains("cmd-8000"), out);
        assertFalse(out.contains("cmd-100\n") || out.contains("cmd-100\""),
                "窗口之外的旧行不应出现(首行可能截断,但其后的行都应可过滤)");
    }

    @Test
    void overflowingNumericArgSaturatesInsteadOfThrowing() throws Exception {
        // R507(审查 §2.4):token 全是数字也可能超出 int 范围;裸 Integer.parseInt 会抛
        // NumberFormatException(未检查)穿透 REPL/TUI 把会话打挂。修复后按"饱和到上限"处理。
        Path audit = dir.resolve("audit.jsonl");
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 250; i++) {
            sb.append(entry("Bash", "cmd-" + i, "ASK")).append('\n');
        }
        Files.writeString(audit, sb.toString());

        String out = assertDoesNotThrow(() -> Cli.handleAudit("9999999999", audit),
                "超 int 范围的条数参数不得抛未检查异常打死会话");
        assertTrue(out.contains("最近 200 条"), "超大条数应饱和到上限 200: " + out);
    }
}
