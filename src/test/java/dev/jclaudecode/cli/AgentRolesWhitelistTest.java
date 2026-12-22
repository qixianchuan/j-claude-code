package dev.jclaudecode.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R476:子代理角色 tools 白名单——frontmatter 解析 + 只能收窄的语义载体。
 */
class AgentRolesWhitelistTest {

    @TempDir
    Path dir;

    @Test
    void toolsFrontmatterParsesIntoWhitelist() throws Exception {
        Path agents = dir.resolve(".jclaudecode").resolve("agents");
        Files.createDirectories(agents);
        Files.writeString(agents.resolve("dev.md"),
                "---\nname: dev\ndescription: 开发型\ntools: read, grep\n---\n角色正文");

        List<AgentRoles.Role> roles = AgentRoles.loadWithHome(dir, Skills.homeDir());
        AgentRoles.Role dev = AgentRoles.resolveRole(roles, "dev");
        assertNotNull(dev, "自定义角色应被解析");
        assertNotNull(dev.allowedTools(), "tools: 应解析进白名单");
        assertEquals(2, dev.allowedTools().size());
        assertTrue(dev.allowedTools().contains("read"));
        assertTrue(dev.allowedTools().contains("grep"));

        // 无 tools: 的角色 → null(不限,既有语义)
        AgentRoles.Role explore = AgentRoles.resolveRole(roles, "explore");
        assertNotNull(explore);
        assertNull(explore.allowedTools(), "未声明白名单 = 不限(既有角色零影响)");

        // resolveRole 未知角色返回 null
        assertNull(AgentRoles.resolveRole(roles, "不存在"));
    }
}
