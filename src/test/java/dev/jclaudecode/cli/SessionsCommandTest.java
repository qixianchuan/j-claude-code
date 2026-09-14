package dev.jclaudecode.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R460/461:/sessions 会话管理(handleSessionsFrom 纯函数注入列表;不碰真实 ~/.jcc)。
 */
class SessionsCommandTest {

    @TempDir
    Path dir;

    private Path writeSession(String id, String name, String body) throws Exception {
        Path f = dir.resolve(id + ".jsonl");
        String meta = name == null
                ? "{\"type\":\"session_meta\",\"provider\":\"anthropic\",\"model\":\"m\",\"cwd\":\"x\"}"
                : "{\"type\":\"session_meta\",\"provider\":\"anthropic\",\"model\":\"m\",\"cwd\":\"x\",\"name\":\""
                        + name + "\"}";
        Files.writeString(f, meta + "\n" + body);
        return f;
    }

    @Test
    void listRenameFindAndSoftDelete() throws Exception {
        Path a = writeSession("aaaaaaaa-1111", "登录修复",
                "{\"type\":\"msg\",\"role\":\"user\",\"message\":{\"content\":[{\"type\":\"text\",\"text\":\"查登录取数\"}]}}\n");
        Path b = writeSession("bbbbbbbb-2222", null,
                "{\"type\":\"msg\",\"role\":\"user\",\"message\":{\"content\":[{\"type\":\"text\",\"text\":\"支付接口调研\"}]}}\n");

        // 列表:两条都出现,有备注显备注
        String list = Cli.handleSessionsFrom(List.of(a, b), "");
        assertTrue(list.contains("登录修复"), "备注应显示: " + list);
        assertTrue(list.contains("aaaaaaaa"), "id 前缀应显示");
        assertTrue(list.contains("支付接口调研"), "无备注显示首条用户消息摘要");

        // rename:按前缀唯一命中
        String renamed = Cli.handleSessionsFrom(List.of(a, b), "rename aaaaaaaa 新名字");
        assertTrue(renamed.contains("新名字"), renamed);
        // rename 后 meta 落盘
        assertTrue(Files.readString(a).contains("\"name\":\"新名字\""), "rename 应写回 meta");

        // find:按内容检索
        String found = Cli.handleSessionsFrom(List.of(a, b), "find 支付接口");
        assertTrue(found.contains("bbbbbbbb"), "find 应命中含关键词的会话: " + found);
        String miss = Cli.handleSessionsFrom(List.of(a, b), "find 不存在的关键词");
        assertTrue(miss.contains("未找到"), miss);

        // rm:软删(文件改名 .deleted-*,列表不再可见)
        String removed = Cli.handleSessionsFrom(List.of(a, b), "rm bbbbbbbb");
        assertTrue(removed.contains("已软删"), removed);
        assertFalse(Files.exists(b), "原文件应已改名");
        assertTrue(Files.list(dir).anyMatch(p -> p.getFileName().toString().startsWith("bbbbbbbb-2222.jsonl.deleted-")),
                "软删文件应保留在原目录");
    }

    /**
     * R494:firstUserSnippet 的第三种行形态——老实现里 content 直接是字符串
     * ({@code {"role":"user","content":"..."}}),不是块数组;平铺与包裹两种
     * 数组形态之外也应能取到摘要,而不是回落"(无备注)"。
     */
    @Test
    void summaryFallsBackToStringContentLegacyLine() throws Exception {
        Path flat = writeSession("cccccccc-3333", null,
                "{\"type\":\"msg\",\"role\":\"user\",\"content\":\"字符串形态平铺行\"}\n");
        Path wrapped = writeSession("dddddddd-4444", null,
                "{\"type\":\"msg\",\"role\":\"user\",\"message\":{\"content\":\"字符串形态包裹行\"}}\n");

        String list = Cli.handleSessionsFrom(List.of(flat, wrapped), "");
        assertTrue(list.contains("字符串形态平铺行"),
                "content 为字符串的平铺行应能取到摘要: " + list);
        assertTrue(list.contains("字符串形态包裹行"),
                "message.content 为字符串的包裹行应能取到摘要: " + list);
    }

    private static void assertFalse(boolean cond, String msg) {
        org.junit.jupiter.api.Assertions.assertFalse(cond, msg);
    }
}
