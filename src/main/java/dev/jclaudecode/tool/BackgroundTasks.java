package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 后台任务登记簿(notes/374,阶段十 G59;学自 Claude Code 的 run_in_background):
 * 长命令(测试/构建)不再堵死一轮对话——BashTool 以 {@code background:true} 启动后
 * 立即返回任务号,输出落盘到任务目录,模型稍后可 Read 日志,用户可用 /tasks 查看。
 *
 * <p><b>生命周期刻意简化(v1)</b>:登记簿只记"启动过什么、进程还活着吗",
 * <u>不</u>捕获退出码——后台进程的退出码要等 wait 才有,而等待违背后台的本意;
 * 成败由日志内容判断(命令自己的输出/错误都在日志里)。
 *
 * <p><b>留存上限</b>:只保留最近 {@link #MAX_KEEP} 个任务目录,防 .jclaudecode 膨胀。
 */
public final class BackgroundTasks {

    /** 最多保留的任务目录数。 */
    public static final int MAX_KEEP = 50;
    /** 后台任务目录名(落在项目配置根 {@code <cwd>/.jclaudecode/} 之下,口径见 notes/379)。 */
    private static final String DIR_NAME = "tasks";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final Path root;
    private final Path cwd;

    /** @param cwd 项目工作目录 */
    public BackgroundTasks(Path cwd) {
        this.cwd = cwd.toAbsolutePath().normalize();
        this.root = dev.jclaudecode.JccPaths.projectAssetDir(this.cwd).resolve(DIR_NAME);
    }

    /**
     * 启动一个后台命令:输出合并重定向到任务日志,立即返回。
     *
     * <p>后台任务不受 timeout 约束——它本来就是"长时间运行"的出路;
     * 停止靠进程自然结束或用户手工处理(任务号与 pid 都在 /tasks 里)。
     *
     * <p><b>序号分配挂类锁</b>(R494 复核):所有调用点都是 {@code new} 临时实例
     * (BashTool.invoke / REPL 与 TUI 的 /tasks),实例级 {@code synchronized} 保护不了
     * "两个实例同时 nextSeq 撞号"——{@code createDirectories} 对已存在目录静默成功,
     * 两个任务会写同一个目录,日志与 meta.json 互相覆盖。故"读目录取 max+1 →
     * 建目录占位"这段读-改-写必须放进 {@code BackgroundTasks.class} 的类锁,
     * 跨实例互斥;进程拉起与 meta 落盘在锁外(慢 IO 不持锁)。
     *
     * @param command 命令串(经平台 shell 执行)
     * @return 面向模型的说明(任务号+日志路径+查看方式);启动失败返回可读错误
     */
    public String start(String command) {
        Path dir = null;
        boolean processStarted = false;
        try {
            final int seq;
            synchronized (BackgroundTasks.class) {
                seq = nextSeq();
                dir = root.resolve(String.format(Locale.ROOT, "%04d", seq));
                Files.createDirectories(dir);
            }
            Path log = dir.resolve("output.log");
            ProcessBuilder pb = ShellRunner.newProcess(command, cwd);
            pb.redirectOutput(ProcessBuilder.Redirect.to(log.toFile()));
            pb.redirectErrorStream(true); // stdout/stderr 合一:后台日志读一份就够
            Process process = pb.start();
            processStarted = true;
            process.getOutputStream().close(); // 不喂 stdin:后台命令不该等输入

            ObjectNode meta = MAPPER.createObjectNode();
            meta.put("id", seq);
            meta.put("command", command);
            meta.put("pid", process.pid());
            meta.put("startedAt", Instant.now().toString());
            Files.writeString(dir.resolve("meta.json"),
                    MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(meta),
                    StandardCharsets.UTF_8, StandardOpenOption.CREATE);
            prune();
            return "已在后台启动任务 #" + seq + "(pid " + process.pid() + "): " + command
                    + "\n日志: " + log + "\n查看进度: Read 该日志,或请用户执行 /tasks。"
                    + "后台任务不受 timeout 约束,结束与否以日志/进程状态为准。";
        } catch (IOException e) {
            // 审查批次 5 修复:仅当**进程根本没起来**时,清掉占位目录。
            // 否则留下一个既没有 meta.json(被 list() 静默跳过)、又不会被 prune 及时
            // 清掉的幽灵目录 —— prune 只删超出 MAX_KEEP 的,而 nextSeq 取 max+1,
            // 于是这个序号被永久占掉,直到目录数量涨过 MAX_KEEP 才被顺带回收。
            //
            // 为什么必须判 processStarted:本方法后半段(meta.json 落盘)也可能抛
            // IOException,那时进程已经在跑、stdout 已重定向到该目录的 output.log。
            // 无条件删目录会留下一个**没人管的后台进程**,日志文件被删、meta 也没有,
            // 比留个空目录更糟。进程拉起与 meta 落盘都在类锁外,但序号唯一,
            // 故"进程未起"时本方法仍独占地拥有该目录,删它安全。
            if (dir != null && !processStarted) {
                try {
                    deleteRecursively(dir);
                } catch (IOException ignored) {
                    // 清理失败不掩盖真正的启动错误
                }
            }
            return "后台启动失败: " + e.getMessage() + "(可改用前台执行重试)";
        }
    }

    /**
     * 任务清单(供 /tasks;新→旧)。
     *
     * @return 人类可读清单;无任务时给出提示
     */
    public synchronized String list() {
        List<Path> dirs = taskDirs();
        if (dirs.isEmpty()) {
            return "(暂无后台任务;Bash 工具传 background:true 可把长命令放后台)";
        }
        StringBuilder sb = new StringBuilder("后台任务(新→旧):");
        for (Path dir : dirs) {
            ObjectNode meta = readMeta(dir);
            if (meta == null) {
                continue;
            }
            int id = meta.path("id").asInt();
            boolean alive = ProcessHandle.of(meta.path("pid").asLong())
                    .map(ProcessHandle::isAlive).orElse(false);
            sb.append('\n').append("  #").append(id)
                    .append(alive ? " [运行中]" : " [已结束]")
                    .append("  ").append(firstLine(meta.path("command").asText("?")))
                    .append("\n      日志: ").append(dir.resolve("output.log"));
        }
        return sb.toString();
    }

    /**
     * R462(G85):终止指定编号的后台任务。级联杀树(R452 口径);任务目录与日志保留
     * (事后可查死前输出)。
     *
     * @return 结果提示(未找到/已终止/已退出)
     */
    public synchronized String kill(int seq) {
        for (Path dir : taskDirs()) {
            ObjectNode meta = readMeta(dir);
            if (meta == null || meta.path("id").asInt() != seq) {
                continue;
            }
            long pid = meta.path("pid").asLong(-1);
            if (pid <= 0) {
                return "#" + seq + " 无有效 pid(元数据损坏),无法终止";
            }
            boolean alive = ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
            if (!alive) {
                return "#" + seq + " 已结束,无需终止";
            }
            BashTool.killProcessTreeByPid(pid);
            boolean stillAlive = ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
            return stillAlive
                    ? "#" + seq + " 终止请求已发出,进程可能仍在退出中(稍后 /tasks 确认)"
                    : "#" + seq + " 已终止(日志保留: " + dir.resolve("output.log") + ")";
        }
        return "未找到任务 #" + seq + "(用 /tasks 查看编号)";
    }

    /**
     * R463(G85):轮末完成通知——返回"上次查看以来变为已结束"的任务的一行摘要
     * (用 .notified 标记文件区分"已通知");无新完成任务时返回 null。
     */
    public synchronized String finishedNotice() {
        StringBuilder sb = new StringBuilder();
        for (Path dir : taskDirs()) {
            ObjectNode meta = readMeta(dir);
            if (meta == null) {
                continue;
            }
            Path notified = dir.resolve(".notified");
            boolean alive = ProcessHandle.of(meta.path("pid").asLong())
                    .map(ProcessHandle::isAlive).orElse(false);
            if (alive || Files.exists(notified)) {
                continue;
            }
            try {
                Files.writeString(notified, "", StandardCharsets.UTF_8);
            } catch (IOException ignored) {
                // 标记失败会导致重复通知,可接受
            }
            String exit = "";
            Path log = dir.resolve("output.log");
            if (Files.isRegularFile(log)) {
                // 审查修复:改逐行流式读只留末行——此前 readAllLines 会把整个日志读进内存,
                // 构建类任务输出几十 MB 时是明显的内存尖峰
                try (var reader = Files.newBufferedReader(log, StandardCharsets.UTF_8)) {
                    String last = null;
                    String line;
                    while ((line = reader.readLine()) != null) {
                        last = line;
                    }
                    if (last != null && !last.isBlank()) {
                        exit = " 末行: " + firstLine(last);
                    }
                } catch (IOException ignored) {
                    // 读不到日志就不带末行
                }
            }
            sb.append(sb.length() == 0 ? "" : "\n")
                    .append("后台任务 #").append(meta.path("id").asInt()).append(" 已结束(")
                    .append(firstLine(meta.path("command").asText("?"))).append(")。")
                    .append(exit);
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private static String firstLine(String s) {
        String line = s.split("\n", 2)[0];
        return line.length() > 120 ? line.substring(0, 120) + "…" : line;
    }

    private List<Path> taskDirs() {
        List<Path> dirs = new ArrayList<>();
        if (!Files.isDirectory(root)) {
            return dirs;
        }
        try (var stream = Files.list(root)) {
            stream.filter(Files::isDirectory)
                    .filter(d -> d.getFileName().toString().matches("\\d{4}"))
                    .sorted(Comparator.reverseOrder())
                    .forEach(dirs::add);
        } catch (IOException e) {
            // 列不出来按空处理
        }
        return dirs;
    }

    private int nextSeq() throws IOException {
        int max = 0;
        for (Path dir : taskDirs()) {
            try {
                max = Math.max(max, Integer.parseInt(dir.getFileName().toString()));
            } catch (NumberFormatException ignored) {
                // 非数字目录名跳过
            }
        }
        return max + 1;
    }

    private void prune() throws IOException {
        List<Path> dirs = taskDirs(); // 新→旧
        for (int i = MAX_KEEP; i < dirs.size(); i++) {
            deleteRecursively(dirs.get(i));
        }
    }

    private ObjectNode readMeta(Path dir) {
        Path meta = dir.resolve("meta.json");
        if (!Files.isRegularFile(meta)) {
            return null;
        }
        try {
            return (ObjectNode) MAPPER.readTree(meta.toFile());
        } catch (IOException e) {
            return null;
        }
    }

    private static void deleteRecursively(Path dir) throws IOException {
        try (var stream = Files.walk(dir)) {
            // R518 同口径(审查 R3):walk 惰性遍历,不可读子目录/坏符号链接在终端操作
            // (.sorted().forEach())时抛 UncheckedIOException —— 转成 IOException,
            // 让调用方按"清理失败"处理,而不是以 RuntimeException 形态炸掉回合。
            try {
                stream.sorted(Comparator.reverseOrder()).forEach(p -> {
                    try {
                        Files.delete(p);
                    } catch (IOException ignored) {
                        // 单项删不掉就留下
                    }
                });
            } catch (java.io.UncheckedIOException e) {
                throw e.getCause();
            }
        }
    }
}
