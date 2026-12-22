package dev.jclaudecode;

import dev.jclaudecode.tool.ProjectTrust;
import dev.jclaudecode.tool.SettingsManager;

import java.io.IOException;
import java.nio.file.Path;

/**
 * 测试辅助：把项目提示词登记到临时信任台账并临时指向该台账（第 67 批）。
 *
 * <p>测试进程串行执行（pom 刻意未开 parallel），调用方必须用 try/finally 或
 * {@code @BeforeEach/@AfterEach} 配对 {@link #install(Path)} / {@link #restore(String)}，
 * 避免污染其它用例。</p>
 */
public final class TestPromptTrust {

    private TestPromptTrust() {
    }

    /** 临时把 {@code jcc.trust.file} 指向给定台账，返回旧值供 restore。 */
    public static String install(Path trustFile) {
        String previous = System.getProperty("jcc.trust.file");
        System.setProperty("jcc.trust.file", trustFile.toAbsolutePath().normalize().toString());
        return previous;
    }

    /** 恢复 {@code jcc.trust.file}。 */
    public static void restore(String previous) {
        if (previous == null) {
            System.clearProperty("jcc.trust.file");
        } else {
            System.setProperty("jcc.trust.file", previous);
        }
    }

    /** 将项目全部提示词文件与 systemAppend 写入台账。 */
    public static void trust(Path cwd, Path trustFile) throws IOException {
        ProjectTrust.trustProjectPrompts(trustFile, cwd);
    }

    /** 登记项目提示词后按生产路径加载 systemAppend（自动安装/恢复临时台账）。 */
    public static String loadSystemAppend(Path cwd, Path trustFile) throws IOException {
        String previous = install(trustFile);
        try {
            trust(cwd, trustFile);
            return SettingsManager.loadSystemAppend(cwd).systemAppend();
        } finally {
            restore(previous);
        }
    }
}
