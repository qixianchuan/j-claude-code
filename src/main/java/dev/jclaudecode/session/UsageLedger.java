package dev.jclaudecode.session;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 用量派生视图（spike：workbuddy T1-23 借鉴 · 聚合永远是派生、可随时删除重建）。
 *
 * <p><b>契约（本类存在的全部理由）</b>：</p>
 * <ol>
 *   <li><b>源是转写里的 {@code usage} 行</b>（逐调用原始粒度，见 {@link UsageRecord}），
 *       本文件只是**派生缓存**；</li>
 *   <li><b>派生值绝不写回源</b> —— 本类只读会话、只写自己的文件；</li>
 *   <li><b>可随时删除重建</b>：删掉本文件后 {@link #rebuild} 必须给出**完全一致**的结果
 *       （这是"聚合没丢粒度"的可执行判据）；</li>
 *   <li><b>自描述头部</b>：{@code derivedFrom} 指回源转写，{@code algo} 标明口径版本 ——
 *       口径变化时读方能立刻看出"这份缓存是哪套算法产出的"，而不是静默按旧口径解读。</li>
 * </ol>
 *
 * <p><b>为什么必须分列 measured / estimated</b>：见 {@link UsageRecord}。报表把两者混算
 * 等于把"供应商告诉你的事实"与"本地推断的结论"混为一谈。</p>
 *
 * <p><b>为什么落 JSON 而不是 SQLite</b>：本仓既有取舍是纯文件持久化、零 DB 依赖
 * （依赖仅 jackson / junit / jline / jna），派生视图不该引入新的持久化栈。</p>
 */
public final class UsageLedger {

    /** 派生文件 schema 版本（结构变化时递增）。 */
    public static final int SCHEMA_VERSION = 1;

    /** 派生口径标识（算法变化时改这里；读方据此判断缓存是否可复用）。 */
    public static final String ALGO = "usage-rows/v1";

    /** 目录名：{@code <globalDataDir>/usage/}。 */
    public static final String DIR_NAME = "usage";

    /**
     * 派生目录覆盖口的系统属性名。
     *
     * <p>与 {@code ProjectTrust} 的 {@code jcc.trust.file} 同一先例，两个用途：
     * ① 让用户把派生缓存搬到别处（HOME 只读或多用户共享的机器）；
     * ② 让测试能走<b>真实生产链路</b>而不碰真实 HOME —— 只换目录位置，不绕过任何逻辑。</p>
     */
    public static final String USAGE_DIR_PROPERTY = "jcc.usage.dir";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private UsageLedger() {
    }

    /**
     * 派生视图根目录：系统属性 {@code jcc.usage.dir} 优先，否则 {@code <globalDataDir>/usage}。
     *
     * @return 派生视图根目录
     */
    public static Path usageDir() {
        String override = System.getProperty(USAGE_DIR_PROPERTY);
        if (override != null && !override.isBlank()) {
            return Path.of(override.strip());
        }
        return dev.jclaudecode.JccPaths.globalDataDir().resolve(DIR_NAME);
    }

    /**
     * 某项目的派生视图路径：{@code <usageDir>/<projectKey>.json}。
     *
     * @param cwd 项目工作目录
     * @return 派生视图文件路径（文件可能尚不存在）
     */
    public static Path fileFor(Path cwd) {
        return fileFor(cwd, usageDir());
    }

    /**
     * 测试接缝：派生视图根目录可注入（测试不必碰真实 {@code ~/.jclaudecode}）。
     *
     * @param cwd       项目工作目录
     * @param usageRoot 派生视图根目录（生产为 {@code <globalDataDir>/usage}）
     * @return 派生视图文件路径
     */
    public static Path fileFor(Path cwd, Path usageRoot) {
        return usageRoot.resolve(Session.projectKey(cwd) + ".json");
    }

    /**
     * 从逐调用原始记录派生聚合视图（纯函数，便于测试与验算）。
     *
     * @param usages       原始用量记录（顺序无关）
     * @param transcriptFile 源转写文件路径，写进头部 {@code derivedFrom}
     * @param derivedAt    派生时刻（Unix 毫秒）
     * @return 派生视图 JSON
     */
    public static ObjectNode derive(List<UsageRecord> usages, Path transcriptFile, long derivedAt) {
        ObjectNode root = MAPPER.createObjectNode();
        root.put("schemaVersion", SCHEMA_VERSION);
        root.put("algo", ALGO);
        root.put("derivedFrom", transcriptFile == null ? "" : transcriptFile.toString());
        root.put("derivedAt", derivedAt);
        root.put("sourceRecords", usages == null ? 0 : usages.size());

        Bucket total = new Bucket();
        Map<String, Bucket> byDay = new TreeMap<>();
        Map<String, Bucket> byProvider = new TreeMap<>();
        Map<String, Bucket> byModel = new TreeMap<>();

        if (usages != null) {
            for (UsageRecord u : usages) {
                if (u == null) {
                    continue;
                }
                total.add(u);
                byDay.computeIfAbsent(dayOf(u.epochMillis()), k -> new Bucket()).add(u);
                byProvider.computeIfAbsent(nullToUnknown(u.providerId()), k -> new Bucket()).add(u);
                byModel.computeIfAbsent(nullToUnknown(u.modelId()), k -> new Bucket()).add(u);
            }
        }

        root.set("totals", total.toJson());
        root.set("byDay", bucketsToJson(byDay, false));
        root.set("byProvider", bucketsToJson(byProvider, false));
        root.set("byModel", bucketsToJson(byModel, false));
        return root;
    }

    /**
     * 从会话的逐调用记录重建派生视图并落盘（覆盖写；调用方无需先删旧文件）。
     *
     * @param session 会话（其 {@link Session#usages()} 即源）
     * @param cwd     项目工作目录（决定落点文件名）
     * @return 写入的文件路径
     * @throws IOException 目录创建或写盘失败
     */
    public static Path rebuild(Session session, Path cwd) throws IOException {
        return rebuild(session, cwd, usageDir(), System.currentTimeMillis());
    }

    /**
     * 测试接缝：落点根目录与派生时刻可注入。
     *
     * @param session   会话
     * @param cwd       项目工作目录
     * @param usageRoot 派生视图根目录
     * @param derivedAt 派生时刻（Unix 毫秒）
     * @return 写入的文件路径
     * @throws IOException 目录创建或写盘失败
     */
    public static Path rebuild(Session session, Path cwd, Path usageRoot, long derivedAt) throws IOException {
        Path file = fileFor(cwd, usageRoot);
        Files.createDirectories(file.getParent());
        ObjectNode view = derive(session == null ? List.of() : session.usages(),
                session == null ? null : session.transcriptFile(), derivedAt);
        // 统一走 PathSafety.atomicReplace：唯一临时名 + ATOMIC_MOVE（不支持时降级普通替换），
        // 避免固定 .tmp 并发互相覆盖或留下半份 JSON。
        dev.jclaudecode.tool.PathSafety.atomicReplace(file,
                MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(view));
        return file;
    }

    /**
     * 读取派生视图（不存在或损坏时返回 {@code null}）。
     *
     * <p>损坏按"没有缓存"处理而不是抛异常：派生视图本就是可重建的缓存，
     * 读不动时调用方应当去重建，而不是让 {@code /usage} 直接失败。</p>
     *
     * @param file 派生视图文件
     * @return 解析出的 JSON；不可用时 null
     */
    public static JsonNode loadFile(Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            return null;
        }
        try {
            JsonNode node = MAPPER.readTree(Files.readString(file, StandardCharsets.UTF_8));
            return node != null && node.isObject() ? node : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /**
     * 读取某项目的派生视图。
     *
     * @param cwd 项目工作目录
     * @return 解析出的 JSON；文件不存在或损坏时 null
     */
    public static JsonNode load(Path cwd) {
        return loadFile(fileFor(cwd));
    }

    /**
     * 转写文件的 mtime（毫秒）；不可读时 -1。
     *
     * <p>用于判断缓存是否过期：{@code derivedAt} 早于转写 mtime 即"源比缓存新"，
     * 应当重建。</p>
     *
     * @param file 转写文件
     * @return mtime 毫秒；不可读时 -1
     */
    public static long sourceMtime(Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            return -1;
        }
        try {
            return Files.getLastModifiedTime(file).toMillis();
        } catch (IOException e) {
            return -1;
        }
    }

    /**
     * 派生缓存是否已过期（源转写比缓存新，或缓存缺失/口径不符）。
     *
     * @param view 已加载的派生视图（可为 null）
     * @param cwd  项目工作目录
     * @return true 表示应当重建
     */
    public static boolean stale(JsonNode view, Path cwd) {
        if (view == null) {
            return true;
        }
        if (!ALGO.equals(view.path("algo").asText(""))
                || view.path("schemaVersion").asInt(-1) != SCHEMA_VERSION) {
            return true; // 口径不符：按"需重建"，不按旧口径解读
        }
        String from = view.path("derivedFrom").asText("");
        if (from.isBlank()) {
            return true; // 没有源线索，不能声称缓存新鲜
        }
        Path source;
        try {
            source = Path.of(from);
            if (!source.isAbsolute() && cwd != null) {
                source = cwd.resolve(source);
            }
        } catch (RuntimeException e) {
            return true; // 头部被改坏（非法路径字符等）：按需重建处理
        }
        long mtime = sourceMtime(source);
        if (mtime <= 0) {
            return true; // 源文件缺失/不可读：不能把陈旧缓存当作新鲜事实
        }
        return view.path("derivedAt").asLong(0) < mtime;
    }

    private static String nullToUnknown(String v) {
        return v == null || v.isBlank() ? "unknown" : v;
    }

    private static String dayOf(long epochMillis) {
        if (epochMillis <= 0) {
            return "unknown";
        }
        return Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()).toLocalDate().toString();
    }

    /** Map<String,Bucket> → JSON 对象；sortKeys=true 时按键排序（此处 Map 已是有序实现）。 */
    private static ObjectNode bucketsToJson(Map<String, Bucket> buckets, boolean sortKeys) {
        ObjectNode node = MAPPER.createObjectNode();
        List<String> keys = new ArrayList<>(sortKeys ? new TreeMap<>(buckets).keySet() : buckets.keySet());
        for (String key : keys) {
            node.set(key, buckets.get(key).toJson());
        }
        return node;
    }

    /**
     * 一个聚合桶：实测与估算**分列**累计。
     *
     * <p>字段与 {@link UsageRecord} 对齐（{@code turns} / {@code input} / {@code output} /
     * {@code cacheRead} / {@code cacheCreation}），方便与原始记录逐项对账。</p>
     */
    private static final class Bucket {

        private final Map<String, long[]> bySource = new LinkedHashMap<>();

        Bucket() {
            bySource.put(UsageRecord.SOURCE_MEASURED, new long[5]);
            bySource.put(UsageRecord.SOURCE_ESTIMATED, new long[5]);
        }

        void add(UsageRecord u) {
            long[] acc = bySource.computeIfAbsent(u.source(), k -> new long[5]);
            acc[0]++;                                     // turns
            acc[1] += Math.max(0, u.inputTokens());       // input
            acc[2] += Math.max(0, u.outputTokens());      // output
            acc[3] += Math.max(0, u.cacheReadTokens());   // cacheRead
            acc[4] += Math.max(0, u.cacheCreationTokens());// cacheCreation
        }

        ObjectNode toJson() {
            ObjectNode node = MAPPER.createObjectNode();
            for (Map.Entry<String, long[]> e : bySource.entrySet()) {
                long[] a = e.getValue();
                ObjectNode src = node.putObject(e.getKey());
                src.put("turns", a[0]);
                src.put("input", a[1]);
                src.put("output", a[2]);
                src.put("cacheRead", a[3]);
                src.put("cacheCreation", a[4]);
            }
            return node;
        }
    }
}
