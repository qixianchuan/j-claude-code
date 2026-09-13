package dev.jclaudecode.session;

import dev.jclaudecode.JccPaths;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * 会话目录的垃圾清理(round 493;机制学自 soloncode-ref 的 {@code SessionJanitor})。
 *
 * <p><b>要解决的问题</b>:每个 cwd 对应 {@code <数据根>/projects} 下的一个项目目录。
 * 测试以临时目录为 cwd 跑一次、子代理起一次,就多一个目录;而"会话目录"本身
 * 是<b>先建目录后写转写</b>的 —— 于是"开过但没写任何内容"的目录与垃圾长得一模一样。
 * 实测某台机器累积 <b>12861 个目录,其中 7227 个完全空</b>,既拖慢 {@code /sessions}
 * 扫描,也让"哪个目录是我的"彻底不可读。
 *
 * <p><b>三条纪律(逐条都有理由,不是随手定的)</b>:
 * <ol>
 *   <li><b>只删"可证明是垃圾"的</b>:目录内除 {@code *.tmp} 崩溃残留外没有任何条目。
 *       认不出来的条目一律保留 —— 尤其是<b>软删的会话</b>
 *       ({@code <id>.jsonl.deleted-<时间戳>} 是 {@code /sessions rm} 留给用户的回收站),
 *       它只要出现就必须整目录放过。</li>
 *   <li><b>新鲜度保护</b>:最近 {@link #DEFAULT_FRESHNESS} 内动过的目录一律跳过。
 *       "已 open 但还没写第一条转写"的活会话,在这个窗口里与本类要清理的目标
 *       <b>完全同形</b>,只有时间能把两者分开。</li>
 *   <li><b>失败不致命</b>:删不掉(句柄占用/权限)就跳过并记数,不中断整批、不抛异常。
 *       清理是维护动作,不该让调用方跟着失败;失败项下次再试即可。</li>
 * </ol>
 *
 * <p>另:<b>扫描到删除之间会再校验一次</b>(见 {@link #purge})——目录可能在两次之间
 * 被写入真实会话,那时必须放弃删除而不是照删不误。
 *
 * <p>本类只读 {@code projects} 根的直接子目录,不递归、不跟随符号链接。
 */
public final class SessionJanitor {

    /** 默认新鲜度保护窗口(分钟)。 */
    public static final Duration DEFAULT_FRESHNESS = Duration.ofMinutes(10);

    /** 唯一被认作"我们自己的瞬时残留"的后缀:流式写盘被杀留下的 {@code <id>.jsonl.tmp}。 */
    private static final String TMP_SUFFIX = ".tmp";

    /**
     * 一次扫描的结果(只读,不动文件系统)。
     *
     * @param scanned  实际检视的目录数
     * @param kept     判定为"可能有用"而保留的目录数
     * @param tooFresh 因新鲜度保护而跳过的目录数
     * @param zombies  判定为垃圾、可用于清理的目录
     */
    public record Scan(int scanned, int kept, int tooFresh, List<Path> zombies) {

        /** 可清理目录数(便于调用方直接报数字)。 */
        public int zombieCount() {
            return zombies.size();
        }
    }

    /**
     * 一次清理的结果。
     *
     * @param deleted  成功删除的目录数
     * @param failures 失败项的人类可读描述(目录名 + 原因),供下次重试
     */
    public record Purge(int deleted, List<String> failures) {
    }

    private SessionJanitor() {
    }

    /**
     * 按生产口径扫描:{@link JccPaths#sessionsRoot()} + {@link #DEFAULT_FRESHNESS}。
     *
     * @return 扫描结果
     */
    public static Scan scan() {
        return scan(JccPaths.sessionsRoot(), DEFAULT_FRESHNESS, System.currentTimeMillis());
    }

    /**
     * 扫描(纯读,可安全预览)。
     *
     * @param projectsRoot 项目目录根;不存在或不是目录时返回全零结果
     * @param freshness    新鲜度保护窗口
     * @param nowMillis    当前时间(注入以便测试不受真实时钟影响)
     * @return 扫描结果
     */
    public static Scan scan(Path projectsRoot, Duration freshness, long nowMillis) {
        List<Path> zombies = new ArrayList<>();
        int scanned = 0;
        int kept = 0;
        int tooFresh = 0;
        if (projectsRoot == null || !Files.isDirectory(projectsRoot)) {
            return new Scan(0, 0, 0, zombies);
        }
        try (Stream<Path> entries = Files.list(projectsRoot)) {
            for (Path dir : (Iterable<Path>) entries::iterator) {
                if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
                    continue; // 根下的散文件不归本类管:不计入、也不动
                }
                scanned++;
                long modified;
                try {
                    modified = Files.getLastModifiedTime(dir, LinkOption.NOFOLLOW_LINKS).toMillis();
                } catch (IOException e) {
                    continue; // 读不到时间戳就当看不见,保守不动
                }
                if (nowMillis - modified < freshness.toMillis()) {
                    tooFresh++;
                    continue;
                }
                if (hasOnlyTransientContent(dir)) {
                    zombies.add(dir);
                } else {
                    kept++;
                }
            }
        } catch (IOException e) {
            // 根目录读不动(权限/并发删除):如实返回已扫到的部分,不抛
        }
        return new Scan(scanned, kept, tooFresh, zombies);
    }

    /**
     * 目录内是否"只有瞬时残留"(空目录也算)。
     *
     * <p>只有 {@value #TMP_SUFFIX} 结尾的条目被认作残留;子目录、会话文件
     * (含软删回收站 {@code .jsonl.deleted-<ts>})、任何不认识的条目都会让它返回
     * {@code false} —— 宁可漏清,不可误删。
     */
    private static boolean hasOnlyTransientContent(Path dir) {
        try (Stream<Path> children = Files.list(dir)) {
            for (Path child : (Iterable<Path>) children::iterator) {
                if (Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)) {
                    return false;
                }
                if (!child.getFileName().toString().endsWith(TMP_SUFFIX)) {
                    return false;
                }
            }
            return true;
        } catch (IOException e) {
            return false; // 读不动就当它有用
        }
    }

    /**
     * 执行清理。
     *
     * <p><b>删除前重新校验</b>:列表可能是几秒前扫出来的,期间某个目录可能刚被写进
     * 一条真实会话(或软删文件)。这里再判一次"只有瞬时残留",不满足就放弃该目录并记为失败,
     * 而不是照扫出来的清单删 —— 扫描与删除之间的窗口必须由删除方兜住。
     *
     * @param zombies 待清理目录(通常来自 {@link #scan})
     * @return 删除数 + 失败项
     */
    public static Purge purge(List<Path> zombies) {
        int deleted = 0;
        List<String> failures = new ArrayList<>();
        if (zombies == null) {
            return new Purge(0, failures);
        }
        for (Path dir : zombies) {
            try {
                purgeOne(dir);
                deleted++;
            } catch (IOException e) {
                String name = dir.getFileName() == null ? dir.toString() : dir.getFileName().toString();
                failures.add(name + "(" + e.getMessage() + ")");
            }
        }
        return new Purge(deleted, failures);
    }

    /** 删掉一个已判定的垃圾目录:先删白名单残留,再删空目录本身。 */
    private static void purgeOne(Path dir) throws IOException {
        if (!hasOnlyTransientContent(dir)) {
            throw new IOException("扫描后内容已变化,跳过");
        }
        try (Stream<Path> children = Files.list(dir)) {
            for (Path child : (Iterable<Path>) children::iterator) {
                Files.delete(child);
            }
        }
        Files.delete(dir);
    }
}
