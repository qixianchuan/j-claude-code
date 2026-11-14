package dev.jclaudecode.tool;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 挂账 6.5 的源码级守护：{@code Hooks.runShell} 的超时分支必须强制关闭 stdin 写端。
 *
 * <p><b>为什么用源码扫描</b>：{@code stdinWriter} 是虚拟线程，泄漏形态（hook 把 stdin
 * 复制到别的 fd 后 sleep，父进程被杀而写端仍在）依赖平台 shell 的 fd 语义，无法在
 * Windows/POSIX 上用同一条单测稳定复现；而"超时路径有没有那一行 close"是确定的代码事实。
 * 本仓 {@code SingleExitDisciplineTest} / {@code PathBoundaryDisciplineTest} 亦用同一手法
 * 把"注释里的规矩"钉成可执行断言。行为侧的机制由 %TEMP% 下的可运行探针实证（见批次报告）。
 */
class HooksStdinWriterAuditTest {

    @Test
    void timeoutPathForceClosesStdinOutputStream() throws Exception {
        Path src = Path.of("src", "main", "java", "dev", "jclaudecode", "tool", "Hooks.java");
        assertTrue(Files.isRegularFile(src),
                "必须能读到 Hooks.java(Maven 工作目录应为项目根),否则本守护会零命中式假绿");
        String code = Files.readString(src, StandardCharsets.UTF_8);

        int start = code.indexOf("if (!finished)");
        assertTrue(start >= 0, "runShell 必须存在超时分支");
        int end = code.indexOf("return new Result(-1", start);
        assertTrue(end > start, "超时分支应完整(以 return Result(-1,...) 收尾)");
        String block = code.substring(start, end);

        // 自检:截取到的确实是超时分支,而不是同名的其它片段
        assertTrue(block.contains("destroyForcibly()"), "自检:块内应含 destroyForcibly()");
        assertTrue(block.contains("stdinWriter.join"), "自检:块内应含 stdinWriter 的有界 join");

        assertTrue(block.contains("getOutputStream().close()"),
                "超时路径必须显式 p.getOutputStream().close():"
                        + " hook 若把 stdin 复制到别的 fd 并 sleep,destroyForcibly() 断管后写端"
                        + "仍被孙进程持有,stdinWriter 会卡在 write 上、join(1000) 后仍泄漏");
    }
}
