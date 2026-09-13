package dev.jclaudecode.tool;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * 文件内容指纹(round 497):给 Edit 的 read-before-write 加一层"内容级"校验。
 *
 * <p><b>为什么 mtime + size 不够</b>:{@link FileStateCache} 原先只记这两者(其类注释自认
 * "同毫秒内的同大小改写检测不到")。两个真实场景会漏:
 * <ul>
 *   <li>外部改写把 {@code foo} 换成 {@code bar} —— <b>字节数一样</b>,size 不变;</li>
 *   <li>某些文件系统/网络盘的 mtime 粒度是秒级,同一秒内的两次写入 mtime 相同。</li>
 * </ul>
 * 两者都会让 Edit 以为"文件还是我读过的那份",于是把外部改动<b>静默覆盖</b>(lost update)。
 * 内容指纹能把这两类都变成"明确拒绝"。
 *
 * <p><b>它是加固而不是证明</b>:哈希是"读时算一次、写前再算一次"的比对,
 * 只能把窗口收窄到两次哈希之间,并不构成原子性;真正的原子性由 Edit 侧的<b>独占文件锁</b>
 * 对"协作写入者"(同为 jcc 的进程)提供。不参与加锁的外部写入者仍可能落在窗口内 ——
 * 这一层如实说明,不假装是完整方案。
 *
 * <p><b>退化行为(必须理解)</b>:文件超过 {@link #MAX_HASH_BYTES} 或读取失败时返回
 * {@code null},表示"本次没有内容指纹可用"。调用方必须把 {@code null} 当作
 * <b>"无法校验"</b>并退回 mtime+size 口径,<b>绝不能当作"内容一致"</b>。
 * 取这个上限的理由:为超大文件在每次 Read 时多做一次全量读不值当,而那类文件
 * 本来也不是 Edit 的主要对象。
 */
final class FileFingerprint {

    /** 超过该大小不再计算内容指纹(退化为 mtime+size 口径)。 */
    static final long MAX_HASH_BYTES = 8L * 1024 * 1024;

    private FileFingerprint() {
    }

    /**
     * 计算文件内容的 SHA-256(小写十六进制)。
     *
     * @param path 目标文件
     * @return 指纹;超过 {@link #MAX_HASH_BYTES} 或读取失败时返回 {@code null}
     *         (=本次无法校验,调用方须退回 mtime+size 口径)
     */
    static String sha256OfFile(Path path) {
        try {
            if (Files.size(path) > MAX_HASH_BYTES) {
                return null;
            }
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            try (InputStream in = Files.newInputStream(path)) {
                int read;
                while ((read = in.read(buffer)) > 0) {
                    digest.update(buffer, 0, read);
                }
            }
            return toHex(digest.digest());
        } catch (IOException e) {
            return null;
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 是 JLS 要求所有实现必备的算法,走不到这里;返回 null 表示无法校验
            return null;
        }
    }

    /**
     * 对已在内存里的字节算同样的指纹。
     *
     * <p>Edit 持锁读到内容后用它比对:与 {@link #sha256OfFile} 是同一算法、同一字节基础,
     * 因此两者可比。
     *
     * @param data 文件字节
     * @return 指纹(SHA-256 必备,不返回 null)
     */
    static String sha256OfBytes(byte[] data) {
        try {
            return toHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用(JDK 实现缺陷)", e);
        }
    }

    private static String toHex(byte[] digest) {
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }
}
