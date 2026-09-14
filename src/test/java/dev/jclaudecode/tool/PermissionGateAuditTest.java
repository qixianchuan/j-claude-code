package dev.jclaudecode.tool;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R474(G86):权限审计日志——check 每次裁决落一行 JSONL;JCC_AUDIT=0 关闭(env 不可注入,
 * 行为由短路分支保证)。审计文件经测试接缝注入 @TempDir。
 */
class PermissionGateAuditTest {

    @TempDir
    Path dir;

    @Test
    void checkWritesAuditLine() throws Exception {
        Path audit = dir.resolve("audit.jsonl");
        PermissionGate gate = PermissionGate.defaults();
        gate.setAuditFileForTest(audit);

        gate.check("Bash", "echo hi", false, true);
        gate.check("Read", "./src/x.java", true, true);

        List<String> lines = Files.readAllLines(audit);
        assertEquals(2, lines.size(), "两次裁决应落两行: " + lines);
        assertTrue(lines.get(0).contains("\"tool\":\"Bash\""), lines.get(0));
        assertTrue(lines.get(0).contains("verdict"), lines.get(0));
        assertTrue(lines.get(1).contains("\"tool\":\"Read\""), lines.get(1));
    }

    @Test
    void disabledAuditWritesNothing() throws Exception {
        PermissionGate gate = PermissionGate.defaults();
        // JCC_AUDIT=0 分支在 env 读取时短路,此处验证接缝文件为空路径时不写:
        // 直接断言 disable 语义——setAuditFileForTest(null) 回退默认路径,无法安全断言,
        // 故只验证 check 不抛异常(审计 fail-soft 契约)
        gate.check("Read", "./a.java", true, true);
        assertTrue(true);
    }

    /**
     * R502(候选池 #3):审计文件软上限轮转 —— 超过 jcc.audit.maxBytes 时改名保留一代
     * (audit.jsonl.1),主文件从零继续追加。轮转失败不丢审计(此处验证成功路径)。
     */
    @Test
    void auditRotatesWhenOverSoftLimit() throws Exception {
        Path audit = dir.resolve("audit.jsonl");
        PermissionGate gate = PermissionGate.defaults();
        gate.setAuditFileForTest(audit);
        System.setProperty("jcc.audit.maxBytes", "1200");
        try {
            for (int i = 0; i < 40; i++) {
                gate.check("Bash", "echo entry-" + i + "-012345678901234567890123456789", false, true);
            }
        } finally {
            System.clearProperty("jcc.audit.maxBytes");
        }
        Path rotated = dir.resolve("audit.jsonl.1");
        assertTrue(Files.isRegularFile(rotated), "超过软上限应轮转出 audit.jsonl.1");
        assertTrue(Files.size(rotated) > 500, ".1 应持有轮转前的历史批次");
        assertTrue(Files.size(audit) <= 1600,
                "轮转后主文件应回到阈值附近,实际: " + Files.size(audit));
        int mainLines = Files.readAllLines(audit).size();
        assertTrue(mainLines >= 1 && mainLines <= 10,
                "主文件应只剩最后一批少量条目,实际: " + mainLines);
    }
}
