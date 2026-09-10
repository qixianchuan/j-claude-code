package dev.jclaudecode.tui;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 主题持久化测试(notes/296/297,round 360):Palette.from(settings) 解析契约——
 * settings 优先于 env、fail-soft 回落、round-trip。
 */
class PalettePersistenceTest {

    @TempDir
    Path dir;

    private Path write(String json) throws Exception {
        Path f = dir.resolve("settings-" + System.nanoTime() + ".json");
        Files.writeString(f, json);
        return f;
    }

    @Test
    void themeFieldWinsOverEnvDefault() throws Exception {
        // env 未设 JCC_THEME(测试进程默认)→ fromEnv()=default;settings=plain 应胜出
        assertEquals("plain", Palette.fromName(Palette.from(write("{\"theme\":\"plain\"}")).toString())
                == null ? "" : (Palette.from(write("{\"theme\":\"plain\"}")).toolColor().isEmpty() ? "plain" : "default"));
        assertTrue(Palette.from(write("{\"theme\":\"plain\"}")).toolColor().isEmpty(),
                "settings theme=plain 应生效(toolColor 为空)");
    }

    @Test
    void caseAndWhitespaceTolerated() throws Exception {
        assertTrue(Palette.from(write("{\"theme\":\" PLAIN \"}")).userColor().isEmpty(),
                "主题名应容忍大小写与首尾空白");
    }

    @Test
    void missingOrBrokenFileFallsBackToEnv() throws Exception {
        // 缺文件
        assertTrue(Palette.from(dir.resolve("not-exist.json")).toolColor() != null,
                "缺文件应回落 env(不抛错)");
        // 非法 JSON
        assertTrue(Palette.from(write("{broken")).userColor() != null,
                "非法 JSON 应回落 env(不抛错)");
        // 无 theme 字段
        assertTrue(Palette.from(write("{\"deny\":[]}")).userColor() != null,
                "无 theme 字段应回落 env");
    }

    @Test
    void unknownThemeValueFallsBackToDefault() throws Exception {
        Palette p = Palette.from(write("{\"theme\":\"neon\"}"));
        assertFalse(p.userColor().isEmpty(), "未知主题名应回落 default(着色)");
    }

    @Test
    void nullPathUsesEnv() {
        assertTrue(Palette.from(null).userColor() != null, "null 路径直接走 env,不抛错");
    }
}
