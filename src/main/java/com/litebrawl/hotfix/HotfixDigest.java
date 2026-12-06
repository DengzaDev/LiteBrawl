package com.litebrawl.hotfix;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 补丁包的规范摘要。
 *
 * <p><b>摘要只有这一份实现</b>：插件（{@link HotfixVerifier}）与签名工具
 * （{@code tools/hotfix-sign/HotfixSigner.java}）都调用这个类，工具用
 * {@code java --class-path target/classes tools/hotfix-sign/HotfixSigner.java ...} 跑。
 * 如果两边各算一份，只要差一个字节序，验签就会永远失败——而这正是这套机制最容易翻车的地方。</p>
 *
 * <p>摘要定义（设计文档 §3.2，逐字节固定）：</p>
 * <ol>
 *   <li>取包内<b>除 {@code hotfix.sig} 以外</b>的全部非目录条目；</li>
 *   <li>按条目名的 UTF-8 字节序升序排序；</li>
 *   <li>每个条目拼接 {@code 名称 + 0x00 + 内容长度(8 字节大端) + 0x00 + 内容}；</li>
 *   <li>对整体取 SHA-256，得到 32 字节摘要 D。签名就是对 D 这 32 字节做 Ed25519 签名。</li>
 * </ol>
 *
 * <p>条目名重复（zip 走私）直接报错：重复名会让「排序后逐条拼接」出现歧义，
 * 必须当成非法包，而不是挑一个算。</p>
 */
public final class HotfixDigest {

    /** 签名文件在包内的名字；它本身不参与摘要计算。 */
    public static final String SIGNATURE_ENTRY = "hotfix.sig";

    /**
     * 单条目读取上限，防止 zip 炸弹把内存吃光（工具与插件用的是同一份常量）。
     *
     * <p>注意这是<b>真实解压后</b>的字节数，不是压缩包目录里写的那个数——后者可以伪造。</p>
     */
    private static final int MAX_ENTRY_BYTES = 32 * 1024 * 1024;
    /** 单包读取总量上限。 */
    private static final long MAX_TOTAL_BYTES = 64L * 1024L * 1024L;

    private HotfixDigest() {
    }

    /**
     * 算补丁包的规范摘要。
     *
     * @param zip .hotfix 包（zip 格式）
     * @return 32 字节 SHA-256 摘要
     * @throws IOException 包读不了 / 有重名条目 / 条目过大
     */
    public static byte[] compute(Path zip) throws IOException {
        if (zip == null) {
            throw new IOException("补丁包路径为空");
        }
        List<Entry> entries = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        long total = 0L;

        try (ZipFile file = new ZipFile(zip.toFile())) {
            Enumeration<? extends ZipEntry> it = file.entries();
            while (it.hasMoreElements()) {
                ZipEntry entry = it.nextElement();
                String name = entry.getName();
                if (entry.isDirectory()) {
                    // 目录条目没有内容，不参与摘要（两端都跳过，行为一致）
                    continue;
                }
                if (SIGNATURE_ENTRY.equals(name)) {
                    // 签名文件本身不参与摘要，否则就成了自引用
                    continue;
                }
                if (name == null || name.isEmpty()) {
                    throw new IOException("压缩包里有一个空名字的条目");
                }
                if (!seen.add(name)) {
                    throw new IOException("压缩包里有重名条目: " + name);
                }
                byte[] content = readEntry(file, entry);
                total += content.length;
                if (total > MAX_TOTAL_BYTES) {
                    throw new IOException("压缩包解压后超过上限（" + MAX_TOTAL_BYTES + " 字节）");
                }
                entries.add(new Entry(name.getBytes(StandardCharsets.UTF_8), content));
            }
        }

        entries.sort((a, b) -> compareUnsigned(a.name, b.name));

        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IOException("运行环境不支持 SHA-256", ex);
        }
        for (Entry entry : entries) {
            digest.update(entry.name);
            digest.update((byte) 0);
            digest.update(longToBytes(entry.content.length));
            digest.update((byte) 0);
            digest.update(entry.content);
        }
        return digest.digest();
    }

    /** 算摘要并直接给十六进制串（展示与固定向量测试用）。 */
    public static String computeHex(Path zip) throws IOException {
        return toHex(compute(zip));
    }

    /** 字节数组转小写十六进制。 */
    public static String toHex(byte[] digest) {
        if (digest == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    private static byte[] readEntry(ZipFile file, ZipEntry entry) throws IOException {
        try (InputStream in = file.getInputStream(entry)) {
            byte[] buffer = new byte[8192];
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            int read;
            while ((read = in.read(buffer)) > 0) {
                if (out.size() + read > MAX_ENTRY_BYTES) {
                    throw new IOException("压缩包条目过大: " + entry.getName());
                }
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        }
    }

    /** 8 字节大端。 */
    private static byte[] longToBytes(long value) {
        byte[] out = new byte[8];
        for (int i = 0; i < 8; i++) {
            out[7 - i] = (byte) ((value >>> (8 * i)) & 0xFF);
        }
        return out;
    }

    /** 无符号字节序比较（UTF-8 字节序）。 */
    private static int compareUnsigned(byte[] a, byte[] b) {
        int len = Math.min(a.length, b.length);
        for (int i = 0; i < len; i++) {
            int diff = (a[i] & 0xFF) - (b[i] & 0xFF);
            if (diff != 0) {
                return diff;
            }
        }
        return a.length - b.length;
    }

    /** 参与摘要计算的一个条目。 */
    private static final class Entry {
        private final byte[] name;
        private final byte[] content;

        Entry(byte[] name, byte[] content) {
            this.name = name;
            this.content = content;
        }
    }
}
