package dev.jclaudecode.session;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 16 批（OPEN-ITEMS §2.25）：{@link Session#summaryLine(Path)} 是 {@code /sessions}
 * 列表路径 —— 必须只读头部做摘要，不得走 {@code resume} 带来整读与删除/修复/告警副作用。
 *
 * <p>旧实现：{@code resume(file)} → 扫全文件（坏行告警）+ {@code repairOrphanToolUses}
 * （stderr「[提示]」）+ 构造器 {@code cleanupStaleTmpFiles}（删 .tmp）。三条各有一例断言，
 * 回退旧实现时全部确定性转红。
 */
class SessionSummaryLineTest {

    @Test
    void summaryLineDoesNotDeleteStaleTmpFiles(@TempDir Path dir) throws Exception {
        String sid = "aaaa1111-2222-3333-4444-555566667777";
        Path session = dir.resolve(sid + ".jsonl");
        Files.writeString(session,
                "{\"type\":\"session_meta\",\"provider\":\"p\",\"model\":\"m\",\"name\":\"会话A\"}\n"
                        + "{\"role\":\"user\",\"content\":[{\"type\":\"text\",\"text\":\"hi\"}]}\n",
                StandardCharsets.UTF_8);
        Path staleTmp = dir.resolve(sid + ".jsonl.wip.tmp");
        Files.writeString(staleTmp, "partial", StandardCharsets.UTF_8);

        String line = Session.summaryLine(session);
        assertTrue(line.contains("会话A"), "摘要应显示 meta 里的 name: " + line);
        assertTrue(Files.exists(staleTmp),
                "只读摘要不得删除 .tmp（旧实现走 resume → cleanupStaleTmpFiles 在列表时顺手删掉）");
    }

    @Test
    void summaryLineDoesNotRepairOrScanWholeTranscript(@TempDir Path dir) throws Exception {
        String sid = "bbbb1111-2222-3333-4444-555566667777";
        Path session = dir.resolve(sid + ".jsonl");
        String meta = "{\"type\":\"session_meta\",\"provider\":\"p\",\"model\":\"m\"}";
        String user = "{\"role\":\"user\",\"content\":[{\"type\":\"text\",\"text\":\"修复登录\"}]}";
        String orphanAssistant = "{\"role\":\"assistant\",\"content\":[{\"type\":\"tool_use\","
                + "\"id\":\"toolu_1\",\"name\":\"Bash\",\"input\":{\"command\":\"ls\"}}]}";
        // 第 4 行是坏 JSON：旧实现 resume 会整读到它并打「[警告] 会话文件第 4 行解析失败」；
        // 第 3 行的孤儿 tool_use 还会触发「[提示] … 已补占位结果」。
        Files.writeString(session,
                meta + "\n" + user + "\n" + orphanAssistant + "\n" + "not-json\n",
                StandardCharsets.UTF_8);

        PrintStream oldErr = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setErr(new PrintStream(captured, true, StandardCharsets.UTF_8));
        String line;
        try {
            line = Session.summaryLine(session);
        } finally {
            System.setErr(oldErr);
        }
        assertTrue(line.contains("修复登录"), "无 name 时回落首条用户消息摘要: " + line);
        String err = captured.toString(StandardCharsets.UTF_8);
        assertFalse(err.contains("[提示]"),
                "读摘要不得触发孤儿 tool_use 占位修复提示（旧实现 resume → repairOrphanToolUses）: " + err);
        assertFalse(err.contains("解析失败"),
                "读摘要不得整读文件触发坏行告警（旧实现扫完整行）: " + err);
    }

    @Test
    void missingFileStillReportsReadFailure(@TempDir Path dir) {
        String line = Session.summaryLine(dir.resolve("no-such-session.jsonl"));
        assertTrue(line.contains("(读取失败)"), "不存在的文件仍应显示读取失败（与旧口径一致）: " + line);
    }
}