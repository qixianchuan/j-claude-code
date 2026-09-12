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

    private static void assertFalse(boolean cond, String msg) {
        org.junit.jupiter.api.Assertions.assertFalse(cond, msg);
    }
}
