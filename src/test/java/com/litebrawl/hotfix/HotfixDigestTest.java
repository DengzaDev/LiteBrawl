package com.litebrawl.hotfix;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 规范摘要的固定向量与一致性。
 *
 * <p>摘要只要差一个字节序，验签就会永远失败——所以这里用两把尺子锁死它：</p>
 * <ol>
 *   <li><b>固定向量</b>：预先算好的 hex 常量，改动字节序必然让这条红；</li>
 *   <li><b>独立实现交叉校验</b>：按设计文档 §3.2 的文字另写一份最小实现，两边必须一致。</li>
 * </ol>
 */
class HotfixDigestTest {

    /**
     * 固定向量：条目 hotfix.yml = "id: vector\napi: 2\n"、notes.txt = "hello"、
     * classes/com/example/Patch.class = CA FE BA BE。
     */
    private static final String VECTOR_DIGEST =
            "bdc714174c69b8f6fe7d001068a2fdc6549afbb81f17b353abe8b806526bad3b";

    @Test
    @DisplayName("固定向量：摘要必须逐字节一致")
    void fixedVectorIsStable(@TempDir Path temp) throws Exception {
        LinkedHashMap<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("hotfix.yml", "id: vector\napi: 2\n".getBytes(StandardCharsets.UTF_8));
        entries.put("notes.txt", "hello".getBytes(StandardCharsets.UTF_8));
        entries.put("classes/com/example/Patch.class", new byte[]{(byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE});
        Path zip = HotfixTestSupport.writeZip(temp, "vector.zip", entries);

        assertEquals(VECTOR_DIGEST, HotfixDigest.computeHex(zip));
    }

    @Test
    @DisplayName("与按规范另写的独立实现结果一致")
    void matchesIndependentImplementation(@TempDir Path temp) throws Exception {
        LinkedHashMap<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("hotfix.yml", "id: vector\napi: 2\n".getBytes(StandardCharsets.UTF_8));
        entries.put("notes.txt", "hello".getBytes(StandardCharsets.UTF_8));
        entries.put("classes/com/example/Patch.class", new byte[]{(byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE});
        Path zip = HotfixTestSupport.writeZip(temp, "vector.zip", entries);

        assertEquals(referenceDigest(zip), HotfixDigest.computeHex(zip),
                "摘要实现必须与规范逐字节一致");
    }

    @Test
    @DisplayName("条目顺序不影响摘要（按名字的 UTF-8 字节序排序）")
    void digestIsOrderIndependent(@TempDir Path temp) throws Exception {
        LinkedHashMap<String, byte[]> first = new LinkedHashMap<>();
        first.put("hotfix.yml", "id: a\n".getBytes(StandardCharsets.UTF_8));
        first.put("b.txt", "b".getBytes(StandardCharsets.UTF_8));
        first.put("a.txt", "a".getBytes(StandardCharsets.UTF_8));

        LinkedHashMap<String, byte[]> second = new LinkedHashMap<>();
        second.put("a.txt", "a".getBytes(StandardCharsets.UTF_8));
        second.put("hotfix.yml", "id: a\n".getBytes(StandardCharsets.UTF_8));
        second.put("b.txt", "b".getBytes(StandardCharsets.UTF_8));

        Path one = HotfixTestSupport.writeZip(temp, "one.zip", first);
        Path two = HotfixTestSupport.writeZip(temp, "two.zip", second);

        assertEquals(HotfixDigest.computeHex(one), HotfixDigest.computeHex(two));
    }

    @Test
    @DisplayName("hotfix.sig 不参与摘要（否则就成了自引用）")
    void signatureEntryIsExcluded(@TempDir Path temp) throws Exception {
        LinkedHashMap<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("hotfix.yml", "id: a\n".getBytes(StandardCharsets.UTF_8));
        Path zip = HotfixTestSupport.writeZip(temp, "signed.zip", entries);
        String before = HotfixDigest.computeHex(zip);

        HotfixTestSupport.appendEntry(zip, HotfixDigest.SIGNATURE_ENTRY, new byte[64]);
        assertEquals(before, HotfixDigest.computeHex(zip));
    }

    @Test
    @DisplayName("多加一个条目 → 摘要必变（摘要覆盖包内全部条目）")
    void extraEntryChangesDigest(@TempDir Path temp) throws Exception {
        LinkedHashMap<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("hotfix.yml", "id: a\n".getBytes(StandardCharsets.UTF_8));
        Path zip = HotfixTestSupport.writeZip(temp, "plain.zip", entries);
        String before = HotfixDigest.computeHex(zip);

        LinkedHashMap<String, byte[]> more = HotfixTestSupport.readZip(zip);
        more.put("classes/Sneaky.class", new byte[]{1, 2, 3});
        Path other = HotfixTestSupport.writeZip(temp, "sneaky.zip", more);

        assertNotEquals(before, HotfixDigest.computeHex(other));
    }

    @Test
    @DisplayName("重名条目直接报错（zip 走私会让摘要有歧义）")
    void duplicateEntryIsRejected(@TempDir Path temp) throws Exception {
        Path zip = temp.resolve("dup.zip");
        HotfixTestSupport.writeZipRaw(zip, List.of(
                Map.entry("hotfix.yml", "id: a\n".getBytes(StandardCharsets.UTF_8)),
                Map.entry("hotfix.yml", "id: evil\n".getBytes(StandardCharsets.UTF_8))));

        IOException error = assertThrows(IOException.class, () -> HotfixDigest.compute(zip));
        assertTrue(error.getMessage().contains("重名条目"), "实际: " + error.getMessage());
    }

    /**
     * 按设计文档 §3.2 的文字另写一份最小实现，只用来交叉校验，不参与生产。
     */
    private static String referenceDigest(Path zip) throws Exception {
        List<String> names = new ArrayList<>();
        Map<String, byte[]> contents = new LinkedHashMap<>();
        try (ZipFile file = new ZipFile(zip.toFile())) {
            Enumeration<? extends ZipEntry> it = file.entries();
            while (it.hasMoreElements()) {
                ZipEntry entry = it.nextElement();
                if (entry.isDirectory() || HotfixDigest.SIGNATURE_ENTRY.equals(entry.getName())) {
                    continue;
                }
                try (InputStream in = file.getInputStream(entry)) {
                    contents.put(entry.getName(), in.readAllBytes());
                    names.add(entry.getName());
                }
            }
        }
        names.sort((a, b) -> compareBytes(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8)));

        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        for (String name : names) {
            byte[] content = contents.get(name);
            buffer.write(name.getBytes(StandardCharsets.UTF_8));
            buffer.write(0);
            long size = content.length;
            for (int i = 7; i >= 0; i--) {
                buffer.write((int) ((size >>> (8 * i)) & 0xFF));
            }
            buffer.write(0);
            buffer.write(content);
        }
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        return HotfixDigest.toHex(digest.digest(buffer.toByteArray()));
    }

    private static int compareBytes(byte[] a, byte[] b) {
        int len = Math.min(a.length, b.length);
        for (int i = 0; i < len; i++) {
            int diff = (a[i] & 0xFF) - (b[i] & 0xFF);
            if (diff != 0) {
                return diff;
            }
        }
        return a.length - b.length;
    }
}
