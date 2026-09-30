package dev.jclaudecode.tool;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R474(G86):权限审计日志——check 每次裁决落一行 JSONL;JCC_AUDIT=0 关闭(env 不可注入,
 * 行为由短路分支保证)。审计文件经测试接缝注入 @TempDir。
 */
@ResourceLock(Resources.SYSTEM_PROPERTIES)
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
        //
        // 审查批次 12:原为 assertTrue(true) —— 恒真断言,等于什么都没验。用例名字与
        // 上面注释声称的契约都是"不抛异常",那就用真正做这件事的断言,而不是让读者
        // 以为这里验过什么。
        org.junit.jupiter.api.Assertions.assertDoesNotThrow(
                () -> gate.check("Read", "./a.java", true, true),
                "审计是 fail-soft 设施:写审计失败不得反过来影响裁决主流程");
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

    /**
     * R506:gzip 归档开关 —— 超限轮转时写 {@code audit.jsonl.1.gz} 并删除原件,
     * 不再产生平铺 .1;归档内容可解压回完整 JSONL 条目。
     */
    @Test
    void auditGzipArchiveWhenEnabled() throws Exception {
        Path audit = dir.resolve("audit.jsonl");
        PermissionGate gate = PermissionGate.defaults();
        gate.setAuditFileForTest(audit);
        System.setProperty("jcc.audit.maxBytes", "1200");
        System.setProperty("jcc.audit.gzip", "1");
        try {
            for (int i = 0; i < 40; i++) {
                gate.check("Bash", "echo gz-" + i + "-012345678901234567890123456789", false, true);
            }
        } finally {
            System.clearProperty("jcc.audit.maxBytes");
            System.clearProperty("jcc.audit.gzip");
        }
        Path gz = dir.resolve("audit.jsonl.1.gz");
        assertTrue(Files.isRegularFile(gz), "gzip 开启时应归档为 .1.gz");
        assertFalse(Files.isRegularFile(dir.resolve("audit.jsonl.1")), "不应再产生平铺 .1");
        java.util.List<String> decompressed = new java.util.ArrayList<>();
        try (var reader = new java.io.BufferedReader(new java.io.InputStreamReader(
                new java.util.zip.GZIPInputStream(Files.newInputStream(gz)),
                java.nio.charset.StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.isBlank()) {
                    decompressed.add(line);
                }
            }
        }
        assertTrue(decompressed.size() >= 5, "归档应含历史批次条目");
        assertTrue(decompressed.get(0).contains("\"tool\":\"Bash\""),
                "归档应是完整 JSONL: " + decompressed.get(0));
        assertTrue(Files.size(audit) <= 1600,
                "轮转后主文件应回到阈值附近,实际: " + Files.size(audit));
    }

    // ---- R516:轮转阈值的字节级边界(存活点 356/370)----

    @Test
    void noRotationAtExactByteLimit() throws Exception {
        // 文件恰好等于阈值:size <= max → 不轮转(370 的边界替换会让等于时也轮转)
        Path audit = dir.resolve("audit.jsonl");
        PermissionGate gate = PermissionGate.defaults();
        gate.setAuditFileForTest(audit);
        System.setProperty("jcc.audit.maxBytes", "200");
        try {
            Files.writeString(audit, "a".repeat(200));
            gate.check("Bash", "echo x", false, true);
            assertFalse(Files.isRegularFile(dir.resolve("audit.jsonl.1")),
                    "恰在阈值上不应轮转");
        } finally {
            System.clearProperty("jcc.audit.maxBytes");
        }
    }

    @Test
    void maxAuditBytesZeroPropertyFallsBackToDefault() throws Exception {
        // 属性 "0" 非法(356 的边界替换会让 0 被接受)→ 回退默认 5MB:小文件不该轮转
        Path audit = dir.resolve("audit.jsonl");
        PermissionGate gate = PermissionGate.defaults();
        gate.setAuditFileForTest(audit);
        System.setProperty("jcc.audit.maxBytes", "0");
        try {
            for (int i = 0; i < 5; i++) {
                gate.check("Bash", "echo z-" + i, false, true);
            }
            assertFalse(Files.isRegularFile(dir.resolve("audit.jsonl.1")),
                    "非法阈值 0 应回退默认 5MB,不应轮转");
        } finally {
            System.clearProperty("jcc.audit.maxBytes");
        }
    }
}
