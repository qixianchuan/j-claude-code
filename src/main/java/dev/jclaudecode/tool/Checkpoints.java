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
 * <p><b>留存上限</b>:只保留最近 {@link #MAX_KEEP} 个检查点,单文件超过
 * {@link #MAX_BLOB_BYTES} 不进快照,且所有检查点总字节数超过 {@link #MAX_TOTAL_BYTES}
 * 时按体积裁掉最旧的 —— 三条闸一起防 .jclaudecode 膨胀到 GB 级(挂账 6.8)。
 * 快照是逐字节拷贝({@code Files.copy}),非 UTF-8 文件也能正确还原。</p>
 *
 * <p><b>v1 边界(记录在案)</b>:只覆盖 Edit/Write 两个有显式路径的写工具;
 * Bash 的写盘对 agent 是不透明的,无法可靠预知会改哪些文件,不纳入快照范围。</p>
 */
public final class Checkpoints {

    /** 最多保留的检查点个数;超出时从最旧开始清理。 */
    public static final int MAX_KEEP = 20;

    /** 单个 blob 上限(字节):超过的文件不进检查点(尽力而为,见类 Javadoc)。 */
    public static final long MAX_BLOB_BYTES = 10L * 1024 * 1024;

    /** 全部检查点的总体积上限(字节):按总字节裁剪最旧的,而非只按个数。 */
    public static final long MAX_TOTAL_BYTES = 200L * 1024 * 1024;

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
    private final long maxBlobBytes;
    private final long maxTotalBytes;

    /**
     * @param cwd 工作目录;传 null 得到空实现(不落盘、不恢复)
     */
    public Checkpoints(Path cwd) {
        this(cwd, MAX_BLOB_BYTES, MAX_TOTAL_BYTES);
    }

    /**
     * 包级测试接缝:注入体积上限,便于在 KB 级数据上验证裁剪逻辑,不必真写几百 MB。
     * 生产始终走 {@link #Checkpoints(Path)} 的默认上限。
     */
    Checkpoints(Path cwd, long maxBlobBytes, long maxTotalBytes) {
        this.cwd = cwd == null ? null : cwd.toAbsolutePath().normalize();
        this.root = cwd == null ? null : dev.jclaudecode.JccPaths.projectAssetDir(cwd).resolve(DIR_NAME);
        this.maxBlobBytes = maxBlobBytes;
        this.maxTotalBytes = maxTotalBytes;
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
            Path dir = root.resolve(dirName(seq));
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
                // 挂账 6.8 ①:单 blob 上限。检查点是"尽力而为"的安全网,不能为一个
                // 超大文件拖垮整个 .jclaudecode(50 文件 × 10MB × 20 个 = 10GB)。
                // 在 addObject / copy 之前判断,既不留下空 entry,也不白拷一份大 blob。
                long size;
                try {
                    size = providedContent != null ? providedContent.length : Files.size(file);
                } catch (IOException e) {
                    skipped++;
                    continue;
                }
                if (size > maxBlobBytes) {
                    System.err.println("[警告] 文件检查点跳过超大文件(>" + maxBlobBytes
                            + " 字节): " + file + " —— 该文件本步无法 /restore");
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
            // R546：manifest 也走原子写（B 批只把 restore 改成 atomicReplaceFrom，这里漏了）。
            // writeValue(toFile) 是原地截断写：中途失败留下的半截 manifest 会被 readManifest
            // 当“该检查点不存在”（→ 整个检查点静默不可恢复），而同一目录下的 blob 还在。
            PathSafety.atomicReplace(dir.resolve("manifest.json"),
                    MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(manifest)
                            + System.lineSeparator());
            prune();
            return seq;
        } catch (Exception e) {
            // 尽力而为:快照失败不阻塞写入,只警告(类 Javadoc 已记录该取舍)
            System.err.println("[警告] 文件检查点创建失败(不影响本次写入,但该步无法 /restore): " + e);
            return -1;
        }
    }

    /** 递归删除目录,失败只忽略(清理空检查点目录用,不参与主流程成败)。 */
    private void deleteQuietly(Path dir) {
        if (dir == null || root == null || !Files.exists(dir)) {
            return;
        }
        try {
            // R529:与 prune 同一锚定口径,防止 junction 把清理带到区外
            PathSafety.deleteRecursively(root, dir);
        } catch (IOException ignored) {
            // 清不掉就算了:空目录不影响正确性,prune 后续会再处理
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
            // R542(P2-7)：改走原子替换。旧实现是原地截断式 copy，与本仓 R518 给 Write/Edit
            // 立论时写的“中途失败会留下半截文件”相悖；而 /restore 恰恰是用户“改坏了想退回”
            // 时走的那条路，中途失败留下的半截比不恢复更糟。
            PathSafety.atomicReplaceFrom(file, blob);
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
        // R547：改用 isInside 而不是词法 startsWith。manifest 里写 "link/x.bin"、而 cwd 内
        // 存在指向区外的 junction 时，startsWith 返回 true 但真实路径在区外 —— 检查点 blob 是
        // /restore 的数据来源，越界即把区外文件读成"历史版本"。同族问题见
        // docs/code-review-2026-11-07-四批独立复核.md §3。
        if (!PathSafety.isInside(base, resolved)) {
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
                    // R542(P2-2)：“写入用 %04d、识别用 \\d{4}”是同一个事实的两张表：seq 到 10000
                    // 时目录名变 5 位 → 对 nextSeq/prune/list 全部不可见 → 之后每次写都算出 seq=10000
                    // 并写进**同一个** 10000/ 目录（manifest 与 blob 互相覆盖）且永不回收。
                    // 枚举侧放宽为“至少 4 位数字”，与 %04d 的实际输出集取并集（兼容存量 4 位目录）。
                    .filter(d -> d.getFileName().toString().matches("\\d{4,}"))
                    .sorted(java.util.Comparator.reverseOrder())
                    .forEach(dirs::add);
        } catch (IOException e) {
            // 列不出来按空处理
        }
        return dirs;
    }

    /** 序号→目录名的**唯一出式**（与 {@code \\d{4,}} 枚举口径配套，不得在其它处再拼一次 %04d）。 */
    static String dirName(int seq) {
        return String.format(Locale.ROOT, "%04d", seq);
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

    /**
     * 清理超出留存上限的检查点(R475:JCC_CHECKPOINT_KEEP 可配)。
     *
     * <p><b>挂账 6.8 ②:个数之外再加一道总体积闸</b>。只按 {@link #MAX_KEEP} 个裁剪时,
     * 每个检查点可以是多文件快照,50 文件 × 10MB × 20 个就是 10GB 落在项目内的
     * {@code .jclaudecode/checkpoints}(会被 IDE/git 扫描)。这里从最旧往新删,直到
     * 所有保留检查点的总字节数不超过 {@link #MAX_TOTAL_BYTES};新→旧列表里最旧的在尾部。
     * 至少保留最新的一个 —— 单个检查点就超限时也不能把安全网整个清空。
     */
    private void prune() throws IOException {
        int keep = effectiveKeep();
        List<Path> dirs = listCheckpointDirs(); // 新→旧
        for (int i = keep; i < dirs.size(); i++) {
            // R529:删除与读路径同一锚定口径,防止目录内 junction 把清理带到区外
            PathSafety.deleteRecursively(root, dirs.get(i));
        }
        List<Path> retained = dirs.subList(0, Math.min(keep, dirs.size()));
        long total = retained.stream().mapToLong(Checkpoints::dirSize).sum();
        for (int i = retained.size() - 1; i >= 1 && total > maxTotalBytes; i--) {
            Path oldest = retained.get(i);
            long size = dirSize(oldest);
            PathSafety.deleteRecursively(root, oldest);
            total -= size;
        }
    }

    /** 检查点目录内普通文件的总字节数(读不到按 0 计,不影响裁剪成败)。 */
    private static long dirSize(Path dir) {
        try (var stream = Files.walk(dir)) {
            return stream.filter(Files::isRegularFile)
                    .mapToLong(p -> {
                        try {
                            return Files.size(p);
                        } catch (IOException ignored) {
                            return 0L;
                        }
                    }).sum();
        } catch (IOException e) {
            return 0L;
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

}
