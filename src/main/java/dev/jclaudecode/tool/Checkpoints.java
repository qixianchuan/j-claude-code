package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 文件检查点(notes/367,阶段十 G56;学自 Gemini CLI 的 checkpointing 与 /restore):
 * Edit/Write 落盘<b>前</b>把目标文件原样快照进 {@code <cwd>/.jclaudecode/checkpoints/},
 * 供 {@code /restore [N]} 把文件回滚到该次修改之前。
 *
 * <p><b>与 /rewind 的分工</b>:/rewind(notes/322)回滚<b>会话消息</b>,文件不动;
 * /restore 回滚<b>文件内容</b>,会话不动。改坏了想后悔的是文件,跑偏了想撤销的是对话——
 * 两个正交的 undo。</p>
 *
 * <p><b>为什么是尽力而为</b>:快照失败(磁盘满、权限)只 {@code System.err} 警告并放行写入
 * ——检查点是安全网,不能反过来挡住正常工作;真要严格的原子性该上事务文件系统。</p>
 *
 * <p><b>留存上限</b>:只保留最近 {@link #MAX_KEEP} 个检查点,防止 .jclaudecode 无限膨胀。
 * 快照是逐字节拷贝({@code Files.copy}),非 UTF-8 文件也能正确还原。</p>
 *
 * <p><b>v1 边界(记录在案)</b>:只覆盖 Edit/Write 两个有显式路径的写工具;
 * Bash 的写盘对 agent 是不透明的,无法可靠预知会改哪些文件,不纳入快照范围。</p>
 */
public final class Checkpoints {

    /** 最多保留的检查点个数;超出时从最旧开始清理。 */
    public static final int MAX_KEEP = 20;

    /** R475:生效留存数——{@code JCC_CHECKPOINT_KEEP} 可覆盖(非法/非正回退默认 20)。 */
    public static int effectiveKeep() {
        String v = System.getenv("JCC_CHECKPOINT_KEEP");
        if (v == null || v.isBlank()) {
            return MAX_KEEP;
        }
        try {
            int parsed = Integer.parseInt(v.strip());
            return parsed > 0 ? parsed : MAX_KEEP;
        } catch (NumberFormatException e) {
            return MAX_KEEP;
        }
    }
    /** 检查点根目录名(cwd 相对)。 */
    private static final String ROOT = ".jclaudecode";
    private static final String DIR_NAME = "checkpoints";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 空实现:直接构造 ToolContext 的测试/无盘场景用,不做任何磁盘写入。 */
    public static Checkpoints noop() {
        return new Checkpoints(null);
    }

    private final Path root; // null = noop
    private final Path cwd;  // null = noop;恢复时做越界校验与相对路径解析

    /**
     * @param cwd 工作目录;传 null 得到空实现(不落盘、不恢复)
     */
    public Checkpoints(Path cwd) {
        this.cwd = cwd == null ? null : cwd.toAbsolutePath().normalize();
        this.root = cwd == null ? null : dev.jclaudecode.JccPaths.projectAssetDir(cwd).resolve(DIR_NAME);
    }

    private boolean isNoop() {
        return root == null;
    }

    /**
     * 在写盘前快照若干文件的当前内容。
     *
     * <p><b>只快照修改前已存在的文件</b>:Write 新建的文件没有"修改前"状态可言,
     * 不进快照——因此 /restore 也<b>不会删除</b>新建文件(保守保留,宁可多留不可误删,
     * 见 {@link #restore});全部入参都是新建场景时,连检查点都不建(没有可回滚的内容)。
     *
     * @param tool  触发快照的工具名(审计用,记入 manifest)
     * @param files 即将被修改的文件(绝对路径;允许部分不存在)
     * @return 检查点序号;空实现/无可快照内容/失败时返回 -1
     */
    public synchronized int record(String tool, List<Path> files) {
        if (isNoop() || files == null || files.isEmpty()) {
            return -1;
        }
        // 只快照真实存在且是普通文件的路径;全是新建场景则没有可回滚的内容,不建检查点
        List<Path> existing = files.stream().filter(Files::isRegularFile).toList();
        if (existing.isEmpty()) {
            return -1;
        }
        return writeCheckpoint(tool, existing, null);
    }

    /**
     * 在写盘前快照<b>单个</b>文件,内容由调用方提供(已在锁内读到的"修改前"字节)。
     *
     * <p><b>为什么需要它</b>(审查 §2.1,round 507):{@link #record} 用 {@code Files.copy}
     * 快照,会在持锁者之外再开一个句柄读同一文件。Windows 的 {@code FileLock} 是<b>强制锁</b>
     * (非建议锁),于是 Edit 在独占锁内调用 {@code record} 时 copy 必然抛
     * {@code FileSystemException},又被吞成警告 → <b>每次 Edit 都不产生检查点</b>,
     * /restore 与 /diff 静默失效。这里改为直接写调用方已读到的字节,不再第二次打开目标文件。
     *
     * @param tool    触发快照的工具名(记入 manifest)
     * @param file    即将被修改的文件(绝对路径)
     * @param content 该文件"修改前"的完整字节(调用方在锁内读到)
     * @return 检查点序号;空实现/失败时返回 -1
     */
    public synchronized int recordBytes(String tool, Path file, byte[] content) {
        if (isNoop() || file == null || content == null) {
            return -1;
        }
        return writeCheckpoint(tool, List.of(file), content);
    }

    /**
     * 真正落盘检查点。{@code providedContent} 非 {@code null} 时仅用于单文件场景:直接写该字节,
     * 不打开目标文件(见 {@link #recordBytes});否则用 {@code Files.copy} 逐个快照。
     */
    private int writeCheckpoint(String tool, List<Path> files, byte[] providedContent) {
        try {
            int seq = nextSeq();
            Path dir = root.resolve(String.format(Locale.ROOT, "%04d", seq));
            Path blobs = dir.resolve("files");
            Files.createDirectories(blobs);

            ObjectNode manifest = MAPPER.createObjectNode();
            manifest.put("seq", seq);
            manifest.put("tool", tool);
            manifest.put("timestamp", Instant.now().toString());
            ArrayNode entries = manifest.putArray("entries");
            int skipped = 0;
            for (Path file : files) {
                // 相对路径存储(便于移动/阅读);恢复时重新解析并做越界校验
                String rel;
                try {
                    rel = cwd.relativize(file.toAbsolutePath()).toString();
                } catch (IllegalArgumentException e) {
                    // Windows 跨盘符无法相对化(审查 round 488):该文件本就在 cwd 之外,
                    // 恢复侧也必然拒绝它,故不快照。单独跳过而不是让整次检查点创建失败
                    // ——此前这一个异常会被外层 catch (Exception) 吞成"检查点创建失败",
                    // 导致同批次的其它文件也静默失去 /restore 能力。
                    skipped++;
                    continue;
                }
                ObjectNode entry = entries.addObject();
                entry.put("path", rel);
                String blob = "files/" + entries.size() + ".bin";
                Path blobPath = dir.resolve(blob);
                if (providedContent != null) {
                    Files.write(blobPath, providedContent);
                } else {
                    Files.copy(file, blobPath, StandardCopyOption.REPLACE_EXISTING);
                }
                entry.put("blob", blob);
            }
            if (entries.isEmpty()) {
                // 全部因跨盘符被跳过:没有可回滚的内容,不留下空检查点目录
                deleteQuietly(dir);
                return -1;
            }
            if (skipped > 0) {
                manifest.put("skippedOutsideCwd", skipped);
            }
            MAPPER.writerWithDefaultPrettyPrinter()
                    .writeValue(dir.resolve("manifest.json").toFile(), manifest);
            prune();
            return seq;
        } catch (Exception e) {
            // 尽力而为:快照失败不阻塞写入,只警告(类 Javadoc 已记录该取舍)
            System.err.println("[警告] 文件检查点创建失败(不影响本次写入,但该步无法 /restore): " + e);
            return -1;
        }
    }

    /** 递归删除目录,失败只忽略(清理空检查点目录用,不参与主流程成败)。 */
    private static void deleteQuietly(Path dir) {
        try {
            if (dir == null || !Files.exists(dir)) {
                return;
            }
            try (var walk = Files.walk(dir)) {
                // R518 同口径(审查 R3):walk 惰性遍历,不可读子目录在终端操作时抛
                // UncheckedIOException —— 转 IOException 走外层"忽略"分支,不让
                // RuntimeException 穿透。本方法本就是"失败只忽略"的清理路径。
                try {
                    walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException ignored) {
                            // 清不掉就算了:空目录不影响正确性,prune 后续会再处理
                        }
                    });
                } catch (java.io.UncheckedIOException e) {
                    throw new IOException(e.getCause());
                }
            }
        } catch (IOException ignored) {
            // 同上
        }
    }

    /** 一个被改过文件在本会话的对照基线。 */
    public record Baseline(String relativePath, Path snapshotFile, boolean snapshotAvailable) {
    }

    /**
     * 收集本会话被 Edit/Write 改过的文件及其**最早**基线快照(notes/384,{@code /diff} 的数据源)。
     *
     * <p><b>为什么取"最早"而不是"最新"</b>:{@code /diff} 要回答"这段会话把文件改成了什么样",
     * 基线必须尽量接近会话开始前的状态,所以按检查点从旧到新扫描、每个文件只认第一次出现。
     *
     * <p><b>已知近似</b>:检查点是滚动保留(20 个),文件若被改过很多次,能拿到的最早快照
     * 可能已经不是真正的会话前状态。这一限制由 {@code /diff} 的输出如实标注,不在本类隐藏。
     *
     * @return 相对路径 → 基线,按首次出现顺序排列
     */
    public synchronized Map<String, Baseline> sessionBaselines() {
        Map<String, Baseline> baselines = new LinkedHashMap<>();
        if (isNoop()) {
            return baselines;
        }
        List<Path> dirs = listCheckpointDirs();
        Collections.reverse(dirs); // 新→旧 反转为 旧→新:先入表者即最早快照
        for (Path dir : dirs) {
            ObjectNode manifest = readManifest(dir);
            if (manifest == null) {
                continue;
            }
            for (JsonNode entry : manifest.path("entries")) {
                String rel = entry.path("path").asText("");
                if (rel.isEmpty() || baselines.containsKey(rel)) {
                    continue; // 已有更早的基线,不覆盖
                }
                Path blob;
                try {
                    // 与 restore 同一套 blob 校验(审查 round 488):否则被篡改的 manifest
                    // 可让 /diff 读出 cwd 外的任意文件内容
                    blob = resolveBlob(dir, entry.path("blob").asText(""));
                } catch (ToolException e) {
                    continue; // 该条数据不可用,跳过
                }
                baselines.put(rel, new Baseline(rel, blob, Files.isRegularFile(blob)));
            }
        }
        return baselines;
    }

    /**
     * 列出检查点(供 {@code /restore} 无参调用)。
     *
     * @return 人类可读清单;没有任何检查点时返回提示文案
     */
    public synchronized String list() {
        if (isNoop()) {
            return "(检查点不可用)";
        }
        List<Path> dirs = listCheckpointDirs();
        if (dirs.isEmpty()) {
            return "(暂无文件检查点;Edit/Write 修改文件时会自动创建)";
        }
        StringBuilder sb = new StringBuilder("文件检查点(新→旧):");
        for (Path dir : dirs) {
            ObjectNode manifest = readManifest(dir);
            if (manifest == null) {
                continue;
            }
            sb.append('\n').append("  #").append(manifest.path("seq").asInt())
                    .append("  ").append(manifest.path("tool").asText("?"))
                    .append("  ").append(manifest.path("timestamp").asText("?"))
                    .append("  ").append(manifest.path("entries").size()).append(" 个文件");
            // R475:列出前 5 个文件路径——/restore 前可见将影响哪些文件(此前只有计数)
            int shown = 0;
            for (JsonNode entry : manifest.path("entries")) {
                if (shown++ >= 5) {
                    sb.append("\n      …(共 ").append(manifest.path("entries").size()).append(" 个)");
                    break;
                }
                sb.append("\n      ").append(entry.path("path").asText("?"));
            }
        }
        sb.append("\n恢复: /restore <编号>");
        return sb.toString();
    }

    /**
     * 恢复到指定检查点:把快照内容逐字节拷回原路径。
     *
     * <p>Write 新建的文件不在快照内,恢复时保持现状(见 {@link #record})。
     * 恢复后的文件 mtime 自然变化——Edit 的 read-before-write 会要求重新 Read,这是预期行为。
     *
     * @param seq 检查点序号({@link #list} 输出里的编号)
     * @return 结果说明
     * @throws IOException              拷贝失败
     * @throws ToolException            manifest 里的路径解析越界(PathSafety 拒绝)
     * @throws IllegalArgumentException 序号不存在或已过期
     */
    public synchronized String restore(int seq) throws IOException, ToolException {
        if (isNoop()) {
            return "(检查点不可用)";
        }
        Path dir = root.resolve(String.format(Locale.ROOT, "%04d", seq));
        ObjectNode manifest = readManifest(dir);
        if (manifest == null) {
            throw new IllegalArgumentException("检查点 #" + seq + " 不存在(可能已过保留期): /restore 查看现有清单");
        }
        StringBuilder sb = new StringBuilder("已恢复到检查点 #" + seq + "("
                + manifest.path("tool").asText("?") + " 之前): ");
        int restored = 0;
        int refused = 0;
        for (JsonNode entry : manifest.path("entries")) {
            String relPath = entry.path("path").asText("");
            Path file;
            Path blob;
            try {
                // 审查 round 488:此前用 PathSafety.resolve(只做词法归一、不判越界),
                // manifest 里写 "../../../.bashrc" 就能写到 cwd 之外。改用 resolveInside
                // 与类 Javadoc 的承诺对齐。
                file = PathSafety.resolveInside(cwd, relPath);
                blob = resolveBlob(dir, entry.path("blob").asText(""));
            } catch (ToolException e) {
                // 单条不合法(越界路径 / 绝对 blob / 数据缺失)只跳过该条,不中断整次恢复
                refused++;
                sb.append("\n  已跳过 ").append(relPath.isEmpty() ? "(空路径)" : relPath)
                        .append(": ").append(e.getMessage());
                continue;
            }
            Files.createDirectories(file.getParent());
            Files.copy(blob, file, StandardCopyOption.REPLACE_EXISTING);
            restored++;
            sb.append("\n  已恢复 ").append(relPath);
        }
        // 口径说明:检查点只记录"修改前已存在"的文件;Write 新建的文件没有快照,
        // /restore 不会删除它们(保守保留,宁可多留不可误删,类 Javadoc 已记录)
        sb.append("\n共恢复 ").append(restored).append(" 个文件")
                .append("(Write 新建的文件不在快照内,保持现状)");
        if (refused > 0) {
            sb.append("\n另有 ").append(refused).append(" 条记录因路径越界或数据缺失被跳过");
        }
        return sb.toString();
    }

    /**
     * 解析 manifest 里的 blob 名(审查 round 488)。
     *
     * <p>blob 只应是检查点目录内的相对文件名({@code files/N.bin})。此前直接
     * {@code dir.resolve(blob)}:若 manifest 写了绝对路径,{@code resolve} 会<b>原样返回</b>
     * 那个绝对路径 —— 配合 {@link #restore} 的拷贝就是"读任意文件并写到目标路径"。
     * 故这里显式拒绝绝对路径与上跳。
     *
     * @param dir      检查点目录
     * @param blobName manifest 里的 blob 字段
     * @return 位于检查点目录内的 blob 路径
     * @throws ToolException blob 为空 / 绝对路径 / 越出检查点目录 / 数据文件缺失
     */
    private static Path resolveBlob(Path dir, String blobName) throws ToolException {
        if (blobName == null || blobName.isBlank()) {
            throw new ToolException("检查点记录缺少 blob 字段");
        }
        Path base = dir.toAbsolutePath().normalize();
        Path raw;
        try {
            raw = Path.of(blobName);
        } catch (RuntimeException e) {
            // Windows 下非法字符(如冒号、竖线)会抛 InvalidPathException(未检查)
            throw new ToolException("检查点 blob 路径非法: " + blobName);
        }
        if (raw.isAbsolute()) {
            throw new ToolException("检查点 blob 不能是绝对路径: " + blobName);
        }
        Path resolved = base.resolve(raw).normalize();
        if (!resolved.startsWith(base)) {
            throw new ToolException("检查点 blob 越出检查点目录: " + blobName);
        }
        if (!Files.isRegularFile(resolved)) {
            throw new ToolException("检查点数据缺失: " + blobName);
        }
        return resolved;
    }

    /** 枚举现有检查点目录,新→旧排序。 */
    private List<Path> listCheckpointDirs() {
        List<Path> dirs = new ArrayList<>();
        if (isNoop() || !Files.isDirectory(root)) {
            return dirs;
        }
        try (var stream = Files.list(root)) {
            stream.filter(Files::isDirectory)
                    .filter(d -> d.getFileName().toString().matches("\\d{4}"))
                    .sorted(java.util.Comparator.reverseOrder())
                    .forEach(dirs::add);
        } catch (IOException e) {
            // 列不出来按空处理
        }
        return dirs;
    }

    /** 下一个可用序号 = 现有最大序号 + 1(目录被手工清过也不会撞号)。 */
    private int nextSeq() throws IOException {
        int max = 0;
        for (Path dir : listCheckpointDirs()) {
            try {
                max = Math.max(max, Integer.parseInt(dir.getFileName().toString()));
            } catch (NumberFormatException ignored) {
                // 非数字目录名跳过
            }
        }
        return max + 1;
    }

    /** 清理超出留存上限(R475:JCC_CHECKPOINT_KEEP 可配)的最旧检查点。 */
    private void prune() throws IOException {
        int keep = effectiveKeep();
        List<Path> dirs = listCheckpointDirs(); // 新→旧
        for (int i = keep; i < dirs.size(); i++) {
            deleteRecursively(dirs.get(i));
        }
    }

    /** 读 manifest;缺失/损坏返回 null(该检查点按不存在处理)。 */
    private ObjectNode readManifest(Path dir) {
        Path manifest = dir.resolve("manifest.json");
        if (!Files.isRegularFile(manifest)) {
            return null;
        }
        try {
            return (ObjectNode) MAPPER.readTree(manifest.toFile());
        } catch (IOException e) {
            return null;
        }
    }

    /** 递归删除检查点目录(仅作用于本类自己的 root 之下,不碰其他路径)。 */
    private static void deleteRecursively(Path dir) throws IOException {
        try (var stream = Files.walk(dir)) {
            // R518 同口径(审查 R3):walk 惰性遍历,不可读子目录在终端操作时抛
            // UncheckedIOException —— 转成 IOException,让调用方按"清理失败"处理。
            try {
                stream.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                    try {
                        Files.delete(p);
                    } catch (IOException ignored) {
                        // 单个文件删不掉就留下,不影响其余清理
                    }
                });
            } catch (java.io.UncheckedIOException e) {
                throw e.getCause();
            }
        }
    }
}
