package dev.jclaudecode.session;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 会话目录键(notes/380,阶段十一 G66)。
 *
 * <p>守护的是一条真实缺陷:旧净化规则把非 ASCII 逐字符替换成下划线,
 * 于是"只有非 ASCII 部分不同"的两个项目目录会碰撞到同一个会话目录,
 * 导致会话互相污染、{@code --resume} 可能恢复错会话。中文/日文路径用户实际高危。
 *
 * <p>测试同时锁住两件事:<b>新键不再碰撞</b>(正向),且<b>旧键确实会碰撞</b>
 * (反向断言——若哪天有人"顺手修好"了旧键,这条会提醒我们兼容读的假设变了)。
 */
class SessionPathKeyTest {

    @TempDir
    Path projectsRoot;

    @Test
    void legacyKeyCollidesForNonAsciiPaths() {
        // 反向断言:证明缺陷真实存在(修复前的行为)
        Path a = Path.of("D:", "项目", "甲");
        Path b = Path.of("D:", "项目", "乙");
        assertEquals(Session.legacyProjectKey(a), Session.legacyProjectKey(b),
                "旧键对'仅非 ASCII 不同'的路径必然碰撞——这正是被修的缺陷");
    }

    @Test
    void newKeyIsUniqueForNonAsciiPaths() {
        Path a = Path.of("D:", "项目", "甲");
        Path b = Path.of("D:", "项目", "乙");
        assertNotEquals(Session.projectKey(a), Session.projectKey(b),
                "新键带哈希尾缀,不同路径必不同键(核心修复)");
    }

    @Test
    void newKeyIsStableAndDirNameSafe() {
        Path cwd = Path.of("D:", "项目", "甲");
        assertEquals(Session.projectKey(cwd), Session.projectKey(cwd), "同路径两次调用必须同键");
        String key = Session.projectKey(cwd);
        assertTrue(key.matches("[A-Za-z0-9_.\\-]+"),
                "键必须只含目录名安全字符(跨平台可落盘): " + key);
        assertFalse(key.contains(".."), "不得含 .. 以免路径穿越: " + key);
    }

    @Test
    void newKeyKeepsReadablePrefix() {
        // 可读前缀是给人看 ~/.jcc/projects/ 时能认出项目;唯一性仍靠哈希尾缀
        String key = Session.projectKey(Path.of("/home/u/code/my-project"));
        assertTrue(key.contains("my-project"), "应保留可读片段: " + key);
        String hash = key.substring(key.length() - 16);
        assertTrue(hash.matches("[0-9a-f]{16}"),
                "末 16 位应是 SHA-256 十六进制前缀(唯一性的来源): " + key);
    }

    @Test
    void readDirsIncludeLegacyOnlyWhenItExists() throws Exception {
        Path cwd = Path.of("D:", "项目", "甲");

        // 旧目录不存在 → 只返回新目录(不凭猜想多扫一个目录)
        List<Path> onlyNew = Session.projectDirsFor(cwd, projectsRoot);
        assertEquals(1, onlyNew.size(), "旧目录不存在时不该多给路径: " + onlyNew);
        assertEquals(projectsRoot.resolve(Session.projectKey(cwd)), onlyNew.get(0));

        // 造出旧目录 → 新目录在前、旧目录追加在后
        Path legacyDir = projectsRoot.resolve(Session.legacyProjectKey(cwd));
        Files.createDirectories(legacyDir);
        List<Path> merged = Session.projectDirsFor(cwd, projectsRoot);
        assertEquals(2, merged.size(), "旧目录存在时应一并纳入读取范围");
        assertEquals(projectsRoot.resolve(Session.projectKey(cwd)), merged.get(0), "新目录优先");
        assertEquals(legacyDir, merged.get(1), "旧目录兼容读");
    }

    @Test
    void listSessionsFindsLegacySessionsForSameCwd() throws Exception {
        // 兼容读的端到端口径:旧布局里已有的会话,升级后仍要能被 --continue/--resume 找到。
        // 用注入的 projects 根复刻同一套推导(生产 ROOT 指真实 ~/.jcc,测试不碰真实目录)。
        Path cwd = Path.of("D:", "项目", "甲");

        Path legacyDir = projectsRoot.resolve(Session.legacyProjectKey(cwd));
        Files.createDirectories(legacyDir);
        Path oldSession = legacyDir.resolve("11111111-2222-3333-4444-555555555555.jsonl");
        Files.writeString(oldSession, "{}\n");

        Path newDir = projectsRoot.resolve(Session.projectKey(cwd));
        Files.createDirectories(newDir);
        Path newSession = newDir.resolve("99999999-2222-3333-4444-555555555555.jsonl");
        Files.writeString(newSession, "{}\n");

        List<Path> found = Session.listSessions(cwd, projectsRoot);

        assertTrue(found.contains(oldSession), "旧键目录里的历史会话必须仍可见: " + found);
        assertTrue(found.contains(newSession), "新键目录里的会话也应可见: " + found);
        assertEquals(2, found.size(), "两处会话合并且不重复: " + found);
    }
}
