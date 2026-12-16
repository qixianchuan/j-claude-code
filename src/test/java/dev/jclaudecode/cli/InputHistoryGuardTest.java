package dev.jclaudecode.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 15 批（OPEN-ITEMS §2.24）：{@link InputHistory} 的无上限轮转 / 流式尾部读 /
 * ANSI 与控制字符净化 / POSIX 0600 权限。
 *
 * <p><b>为什么用字面量而不是生产常量</b>：先红阶段会把 {@code InputHistory.java} 临时回退到
 * 旧实现（没有 {@code MAX_BYTES_PROPERTY} / {@code sanitize} 等新成员），本测试只经既有公开
 * API（{@code append}/{@code recent}）+ 文件内容断言，保证旧实现可编译并确定性转红。
 */
class InputHistoryGuardTest {

    @TempDir
    Path dir;

    private static String format(int i) {
        return String.format("cmd-%03d", i);
    }

    @Test
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void historyRotatesWhenExceedingMaxBytes() throws Exception {
        String key = "jcc.history.maxBytes";
        String prev = System.getProperty(key);
        try {
            System.setProperty(key, "100");
            Path file = dir.resolve("history");
            InputHistory h = new InputHistory(file);
            for (int i = 1; i <= 45; i++) {
                h.append(format(i));
            }
            Path rotated = file.resolveSibling("history.1");
            assertTrue(Files.exists(rotated), "超过软上限必须把当前历史轮转到 history.1（旧实现永不轮转）");
            assertFalse(Files.readString(file, StandardCharsets.UTF_8).isEmpty(), "轮转后当前文件仍可继续写入");
            assertTrue(Files.size(file) <= 100 + 16,
                    "当前历史文件必须被软上限约束住（旧实现无限增长）: " + Files.size(file));
            List<String> recent = h.recent(3);
            assertEquals(List.of(format(43), format(44), format(45)), recent, "最近条目仍按时间正序返回");
            String archived = Files.readString(rotated, StandardCharsets.UTF_8);
            assertTrue(archived.contains("cmd-"), "轮转档案应是较早的历史: " + archived);
            assertFalse(archived.contains(format(45)), "最新条目应留在当前历史文件而非被轮转走");
        } finally {
            restore(key, prev);
        }
    }

    @Test
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void defaultThresholdRotatesAtHalfMiB() throws Exception {
        String key = "jcc.history.maxBytes";
        String prev = System.getProperty(key);
        System.clearProperty(key);
        try {
            Path file = dir.resolve("history");
            // 直接预置 > 512KiB 的历史文件,再 append 一条 → 默认阈值下应轮转
            StringBuilder big = new StringBuilder(600 * 1024);
            while (big.length() < 600 * 1024) {
                big.append("old-line-abcdefghij\n");
            }
            Files.writeString(file, big.toString(), StandardCharsets.UTF_8);
            InputHistory h = new InputHistory(file);
            h.append("fresh");
            assertTrue(Files.exists(file.resolveSibling("history.1")),
                    "默认 512KiB 软上限下超限历史应轮转到 history.1（旧实现永不轮转）");
            assertEquals(List.of("fresh"), h.recent(5), "轮转后当前文件只含新写入条目");
        } finally {
            restore(key, prev);
        }
    }

    @Test
    void recentReadsLargeHistoryTailOnly() throws Exception {
        Path file = dir.resolve("history");
        StringBuilder sb = new StringBuilder(5000 * 10);
        for (int i = 1; i <= 5000; i++) {
            sb.append("cmd-").append(i).append('\n');
        }
        Files.writeString(file, sb.toString(), StandardCharsets.UTF_8);
        List<String> recent = new InputHistory(file).recent(20);
        assertEquals(20, recent.size(), "只取末尾 20 条");
        List<String> expected = new ArrayList<>();
        for (int i = 4981; i <= 5000; i++) {
            expected.add("cmd-" + i);
        }
        assertEquals(expected, recent, "流式尾部读的 5000 行文件结果必须与整读语义一致");
    }

    @Test
    void recentSanitizesLegacyFileWithEscapesAndControls() throws Exception {
        Path file = dir.resolve("history");
        Files.writeString(file,
                "before\u001B[31mred\u001B[0m\u0007after\nnext\r\nthird\n",
                StandardCharsets.UTF_8);
        List<String> recent = new InputHistory(file).recent(10);
        assertEquals(3, recent.size(), "按行读出 3 条");
        assertEquals("beforered after", recent.get(0),
                "旧文件里的 CSI 色码应被剥掉、BEL 控制字符折叠为空格（旧实现原样回显到终端）");
        assertEquals("next", recent.get(1));
        assertEquals("third", recent.get(2));
        for (String line : recent) {
            assertFalse(line.contains("\u001B"), "回读结果不得含 ESC: " + line);
            for (int i = 0; i < line.length(); i++) {
                assertFalse(Character.isISOControl(line.charAt(i)),
                        "回读结果不得含控制字符: " + line);
            }
        }
    }

    @Test
    void appendSanitizesBeforeWritingAndFlattensControlChars() throws Exception {
        Path file = dir.resolve("history");
        InputHistory h = new InputHistory(file);
        h.append("a\u001B[31mb\u0007c\nd");
        String raw = Files.readString(file, StandardCharsets.UTF_8);
        assertFalse(raw.contains("\u001B"), "落盘内容不得含 ESC 转义序列: " + raw);
        assertFalse(raw.contains("\u0007"), "落盘内容不得含 BEL 控制字符: " + raw);
        assertEquals(1, Files.readAllLines(file, StandardCharsets.UTF_8).size(),
                "一次输入一条记录（换行折叠为空格）: " + raw);
        assertEquals(List.of("ab c d"), h.recent(5));
    }

    @Test
    void historyFileCreatedOwnerOnlyWhenPosixSupported() throws Exception {
        Path file = dir.resolve("history");
        new InputHistory(file).append("secret-token");
        try {
            assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(file),
                    "历史可能含粘贴的密钥,POSIX 上必须 0600（旧实现按 umask 644）");
        } catch (UnsupportedOperationException windows) {
            // Windows 无 POSIX 权限视图:本用例只验证无异常（文件权限由 ACL 管）
        }
    }

    private static void restore(String key, String prev) {
        if (prev == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, prev);
        }
    }
}