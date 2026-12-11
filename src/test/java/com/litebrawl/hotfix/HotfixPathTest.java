package com.litebrawl.hotfix;

import com.litebrawl.LiteBrawlPlugin;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 热更新的来源限制与包结构防护。
 *
 * <p>覆盖设计文档 §8.3 的用例 11–18：路径穿越、绝对路径 / 盘符、子目录、符号链接、
 * 非 {@code .hotfix} 扩展名、ZIP Slip、重名条目、体量上限。</p>
 */
class HotfixPathTest {

    private final Path root = Path.of("build", "hotfix-cache").toAbsolutePath().normalize();

    // ---------------- 缓存目录内的路径解析 ----------------

    @Test
    @DisplayName("正常条目解析到缓存目录内")
    void normalEntryIsAllowed() {
        Path target = HotfixLoader.resolveSafe(root, "com/litebrawl/patch/MyPatch.class");
        assertNotNull(target);
        assertEquals(root.resolve("com/litebrawl/patch/MyPatch.class"), target);
    }

    @Test
    @DisplayName("相对路径穿越被拒绝")
    void traversalIsRejected() {
        assertNull(HotfixLoader.resolveSafe(root, "../evil.class"));
        assertNull(HotfixLoader.resolveSafe(root, "../../evil.class"));
        assertNull(HotfixLoader.resolveSafe(root, "a/b/../../../evil.class"));
        assertNull(HotfixLoader.resolveSafe(root, "classes/../../evil.class"));
    }

    @Test
    @DisplayName("空值与空串直接拒绝")
    void blankIsRejected() {
        assertNull(HotfixLoader.resolveSafe(root, null));
        assertNull(HotfixLoader.resolveSafe(root, ""));
        assertNull(HotfixLoader.resolveSafe(root, "   "));
    }

    @Test
    @DisplayName("带 .. 但仍在目录内（父目录 + 回自身）是允许的")
    void innerDotDotIsAllowed() {
        Path target = HotfixLoader.resolveSafe(root, "a/../b/Patch.class");
        assertNotNull(target);
        assertEquals(root.resolve("b/Patch.class"), target);
    }

    // ---------------- 补丁目录里的文件名解析 ----------------

    @Test
    @DisplayName("文件名里的路径分隔符必须被拒绝（resolve 入口）")
    void resolveRejectsSeparators() {
        Path dir = Path.of("build", "hotfix-folder-test");
        for (String bad : new String[]{
                "../../../../tmp/evil.zip",
                "..\\..\\evil.zip",
                "sub/dir/patch.hotfix",
                "C:\\Windows\\evil.zip",
                "..",
        }) {
            assertNull(HotfixLoader.resolveInFolder(dir, bad),
                    "应拒绝带路径分隔符的文件名: " + bad);
        }
        assertNull(HotfixLoader.resolveInFolder(dir, null));
        assertNull(HotfixLoader.resolveInFolder(dir, ""));
    }

    @Test
    @DisplayName("绝对路径与 Windows 盘符被拒绝")
    void resolveRejectsAbsolutePaths() {
        Path dir = Path.of("build", "hotfix-folder-test");
        for (String bad : new String[]{
                "/etc/passwd",
                "\\\\server\\share\\evil.hotfix",
                "C:evil.hotfix",
                "d:\\tmp\\evil.hotfix",
        }) {
            assertNull(HotfixLoader.resolveInFolder(dir, bad),
                    "应拒绝绝对路径: " + bad);
        }
    }

    @Test
    @DisplayName("只接受 .hotfix 扩展名")
    void resolveRejectsOtherExtensions() throws Exception {
        Path dir = Files.createTempDirectory("lb-hotfix");
        Files.writeString(dir.resolve("ok.hotfix"), "x");
        Files.writeString(dir.resolve("bad.zip"), "x");
        Files.writeString(dir.resolve("bad.jar"), "x");

        assertNotNull(HotfixLoader.resolveInFolder(dir, "ok.hotfix"));
        assertNotNull(HotfixLoader.resolveInFolder(dir, "ok"), "不带扩展名时自动补 .hotfix");
        assertNull(HotfixLoader.resolveInFolder(dir, "bad.zip"));
        assertNull(HotfixLoader.resolveInFolder(dir, "bad.jar"));
        assertNull(HotfixLoader.resolveInFolder(dir, "bad"));
    }

    @Test
    @DisplayName("只认目录直属的补丁文件")
    void resolveAcceptsDirectChildOnly(@TempDir Path temp) throws Exception {
        Path folder = Files.createDirectories(temp.resolve("HotFix"));
        Files.writeString(folder.resolve("direct.hotfix"), "x");
        Path sub = Files.createDirectories(folder.resolve("sub"));
        Files.writeString(sub.resolve("nested.hotfix"), "x");

        assertNotNull(HotfixLoader.resolveInFolder(folder, "direct.hotfix"));
        assertNull(HotfixLoader.resolveInFolder(folder, "nested.hotfix"),
                "子目录里的补丁不是直属文件，必须拒绝");
    }

    @Test
    @DisplayName("符号链接 / 目录联接指向目录外一律拒绝")
    void resolveRejectsLinksEscapingFolder(@TempDir Path temp) throws Exception {
        Path folder = Files.createDirectories(temp.resolve("HotFix"));
        Path outside = Files.createDirectories(temp.resolve("outside"));
        Path outsideFile = outside.resolve("evil.hotfix");
        Files.writeString(outsideFile, "x");

        // 目录联接（Windows）或符号链接（其它系统）：整条路径重定向到目录外
        Path link = folder.resolve("escape");
        boolean linked = HotfixTestSupport.createDirectoryLink(link, outside);
        if (linked) {
            assertNull(HotfixLoader.resolveInFolder(folder, "escape/evil.hotfix"),
                    "通过目录联接指向目录外的补丁必须拒绝");
            // 联接里的文件本身也不是「直属文件」
            assertNull(HotfixLoader.resolveInFolder(folder, "evil.hotfix"));
        }

        // 文件级符号链接：符号链接本身直接拒
        Path fileLink = folder.resolve("link.hotfix");
        boolean fileLinked = HotfixTestSupport.createFileLink(fileLink, outsideFile);
        if (fileLinked) {
            assertNull(HotfixLoader.resolveInFolder(folder, "link.hotfix"),
                    "符号链接指向的补丁必须拒绝");
        }
        // 两种链接都建不出来的话这条用例就白跑了——直接判失败，别让它静默通过
        assertTrue(linked || fileLinked,
                "环境必须至少支持一种链接（Windows 的目录联接或符号链接），否则这条用例等于没跑");
    }

    // ---------------- 包结构 ----------------

    @Test
    @DisplayName("ZIP 条目名里有 .. 路径穿越 → 整包拒绝")
    void zipSlipEntryIsRejected(@TempDir Path temp) throws Exception {
        HotfixTestSupport.FakeHost host = new HotfixTestSupport.FakeHost(temp.resolve("data"));
        HotfixLoader loader = new HotfixLoader(host,
                HotfixTestSupport.policy(temp.resolve("data"), HotfixPolicy.Level.PERMISSIVE, true, false));

        LinkedHashMap<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("hotfix.yml", HotfixTestSupport.utf8("id: slip\napi: 2\n"));
        entries.put("../../evil.class", new byte[]{1, 2, 3});
        Path patch = HotfixTestSupport.install(host, "slip.hotfix", entries);

        String error = loader.apply("slip.hotfix");
        assertNotNull(error, "ZIP Slip 必须被拒绝");
        assertTrue(error.contains("路径穿越") || error.contains("越界"),
                "拒绝原因应点名路径穿越，实际: " + error);
    }

    @Test
    @DisplayName("ZIP 条目名是绝对路径 → 整包拒绝")
    void absoluteEntryNameIsRejected(@TempDir Path temp) throws Exception {
        HotfixTestSupport.FakeHost host = new HotfixTestSupport.FakeHost(temp.resolve("data"));
        HotfixLoader loader = new HotfixLoader(host,
                HotfixTestSupport.policy(temp.resolve("data"), HotfixPolicy.Level.PERMISSIVE, true, false));

        LinkedHashMap<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("hotfix.yml", HotfixTestSupport.utf8("id: abs\napi: 2\n"));
        entries.put("/etc/evil.txt", new byte[]{1});
        Path patch = HotfixTestSupport.install(host, "abs.hotfix", entries);

        String error = loader.apply("abs.hotfix");
        assertNotNull(error, "绝对路径条目必须被拒绝");
        assertTrue(error.contains("绝对路径"), "拒绝原因应点名绝对路径，实际: " + error);
    }

    @Test
    @DisplayName("ZIP 内重名条目（zip 走私）→ 整包拒绝")
    void duplicateEntryIsRejected(@TempDir Path temp) throws Exception {
        HotfixTestSupport.FakeHost host = new HotfixTestSupport.FakeHost(temp.resolve("data"));
        HotfixLoader loader = new HotfixLoader(host,
                HotfixTestSupport.policy(temp.resolve("data"), HotfixPolicy.Level.PERMISSIVE, true, false));

        Path patch = HotfixTestSupport.install(host, "dup.hotfix", new LinkedHashMap<>(Map.of(
                "hotfix.yml", HotfixTestSupport.utf8("id: dup\napi: 2\n"))));
        // 手工造一个重名条目（zip 走私）
        HotfixTestSupport.writeZipRaw(patch, List.of(
                Map.entry("hotfix.yml", HotfixTestSupport.utf8("id: dup\napi: 2\n")),
                Map.entry("hotfix.yml", HotfixTestSupport.utf8("id: evil\napi: 2\n"))));

        String error = loader.apply("dup.hotfix");
        assertNotNull(error, "重名条目必须被拒绝");
        assertTrue(error.contains("重名条目"), "拒绝原因应点名重名条目，实际: " + error);
    }

    @Test
    @DisplayName("class 数量超上限 → 整包拒绝")
    void classCountOverLimitIsRejected(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        HotfixTestSupport.FakeHost host = new HotfixTestSupport.FakeHost(data);
        HotfixPolicy policy = HotfixTestSupport.policy(data, HotfixPolicy.Level.PERMISSIVE, true, false)
                .withMaxClassFiles(1);
        HotfixLoader loader = new HotfixLoader(host, policy);

        LinkedHashMap<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("hotfix.yml", HotfixTestSupport.utf8("id: many\napi: 2\n"));
        entries.put("classes/A.class", new byte[]{1});
        entries.put("classes/B.class", new byte[]{2});
        HotfixTestSupport.install(host, "many.hotfix", entries);

        String error = loader.apply("many.hotfix");
        assertNotNull(error, "class 数量超上限必须被拒绝");
        assertTrue(error.contains("超过上限"), "拒绝原因应点名上限，实际: " + error);
    }

    @Test
    @DisplayName("class 体积超上限 → 整包拒绝")
    void classBytesOverLimitIsRejected(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        HotfixTestSupport.FakeHost host = new HotfixTestSupport.FakeHost(data);
        HotfixPolicy policy = HotfixTestSupport.policy(data, HotfixPolicy.Level.PERMISSIVE, true, false)
                .withMaxClassBytes(4L);
        HotfixLoader loader = new HotfixLoader(host, policy);

        LinkedHashMap<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("hotfix.yml", HotfixTestSupport.utf8("id: big\napi: 2\n"));
        entries.put("classes/Big.class", new byte[100]);
        HotfixTestSupport.install(host, "big.hotfix", entries);

        String error = loader.apply("big.hotfix");
        assertNotNull(error, "class 体积超上限必须被拒绝");
        assertTrue(error.contains("超过上限"), "拒绝原因应点名上限，实际: " + error);
    }

    @Test
    @DisplayName("补丁包体积超上限 → 整包拒绝")
    void patchBytesOverLimitIsRejected(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        HotfixTestSupport.FakeHost host = new HotfixTestSupport.FakeHost(data);
        HotfixPolicy policy = HotfixTestSupport.policy(data, HotfixPolicy.Level.PERMISSIVE, true, false)
                .withMaxPatchBytes(64);
        HotfixLoader loader = new HotfixLoader(host, policy);

        LinkedHashMap<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("hotfix.yml", HotfixTestSupport.utf8("id: huge\napi: 2\ndescription: "
                + "x".repeat(500) + "\n"));
        HotfixTestSupport.install(host, "huge.hotfix", entries);

        String error = loader.apply("huge.hotfix");
        assertNotNull(error, "包体积超上限必须被拒绝");
        assertTrue(error.contains("超过上限"), "拒绝原因应点名上限，实际: " + error);
    }

    @Test
    @DisplayName("补丁目录外的东西一律加载不到")
    void resolveNeverEscapesFolder(@TempDir Path temp) throws Exception {
        Path folder = Files.createDirectories(temp.resolve("HotFix"));
        Path outside = Files.createDirectories(temp.resolve("outside"));
        Files.writeString(outside.resolve("evil.hotfix"), "x");

        assertNull(HotfixLoader.resolveInFolder(folder, "evil.hotfix"));
        assertNull(HotfixLoader.resolveInFolder(folder, "../outside/evil.hotfix"));
    }
}

/**
 * 测试公用支撑：造补丁包、假宿主、密钥对。
 *
 * <p>放在同一个文件里，避免再多一个测试类；测试之间共用同一套造包逻辑。</p>
 */
final class HotfixTestSupport {

    private HotfixTestSupport() {
    }

    static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    /** 造一个 zip（补丁包）。 */
    static Path writeZip(Path dir, String name, LinkedHashMap<String, byte[]> entries) throws IOException {
        Files.createDirectories(dir);
        Path file = dir.resolve(name);
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(file))) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                out.putNextEntry(new ZipEntry(entry.getKey()));
                out.write(entry.getValue());
                out.closeEntry();
            }
        }
        return file;
    }

    /** 把补丁包放进 <数据目录>/HotFix/ 并返回路径。 */
    static Path install(HotfixLoader.Host host, String name, LinkedHashMap<String, byte[]> entries)
            throws IOException {
        Path folder = host.dataFolder().resolve("HotFix");
        return writeZip(folder, name, entries);
    }

    /** 读出包里全部条目（重名会被折叠，测重名要用 appendDuplicateEntry）。 */
    static LinkedHashMap<String, byte[]> readZip(Path zip) throws IOException {
        LinkedHashMap<String, byte[]> out = new LinkedHashMap<>();
        try (ZipFile file = new ZipFile(zip.toFile())) {
            Enumeration<? extends ZipEntry> it = file.entries();
            while (it.hasMoreElements()) {
                ZipEntry entry = it.nextElement();
                if (entry.isDirectory()) {
                    continue;
                }
                try (InputStream in = file.getInputStream(entry)) {
                    out.put(entry.getName(), in.readAllBytes());
                }
            }
        }
        return out;
    }

    /** 往包里补一个条目（重写 zip）。 */
    static void appendEntry(Path zip, String name, byte[] content) throws IOException {
        LinkedHashMap<String, byte[]> entries = readZip(zip);
        entries.put(name, content);
        Path temp = zip.resolveSibling(zip.getFileName() + ".tmp");
        writeZip(temp.getParent(), temp.getFileName().toString(), entries);
        Files.move(temp, zip, StandardCopyOption.REPLACE_EXISTING);
    }

    /**
     * 直接按 ZIP 结构写盘，允许出现重名条目。
     *
     * <p>{@link java.util.zip.ZipOutputStream} 不允许重名，所以「zip 走私」这种
     * 载荷只能手写字节造出来。</p>
     */
    static void writeZipRaw(Path file, List<Map.Entry<String, byte[]>> entries) throws IOException {
        Files.createDirectories(file.getParent());
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        List<Integer> offsets = new ArrayList<>();
        for (Map.Entry<String, byte[]> entry : entries) {
            byte[] name = entry.getKey().getBytes(StandardCharsets.UTF_8);
            byte[] data = entry.getValue();
            CRC32 crc = new CRC32();
            crc.update(data);
            offsets.add(out.size());
            writeInt(out, 0x04034b50);
            writeShort(out, 20);
            writeShort(out, 0);
            writeShort(out, 0);   // stored，不压缩
            writeShort(out, 0);
            writeShort(out, 0);
            writeInt(out, (int) crc.getValue());
            writeInt(out, data.length);
            writeInt(out, data.length);
            writeShort(out, name.length);
            writeShort(out, 0);
            out.writeBytes(name);
            out.writeBytes(data);
        }
        int cdOffset = out.size();
        for (int i = 0; i < entries.size(); i++) {
            byte[] name = entries.get(i).getKey().getBytes(StandardCharsets.UTF_8);
            byte[] data = entries.get(i).getValue();
            CRC32 crc = new CRC32();
            crc.update(data);
            writeInt(out, 0x02014b50);
            writeShort(out, 20);
            writeShort(out, 20);
            writeShort(out, 0);
            writeShort(out, 0);
            writeShort(out, 0);
            writeShort(out, 0);
            writeInt(out, (int) crc.getValue());
            writeInt(out, data.length);
            writeInt(out, data.length);
            writeShort(out, name.length);
            writeShort(out, 0);
            writeShort(out, 0);
            writeShort(out, 0);
            writeShort(out, 0);
            writeInt(out, 0);
            writeInt(out, offsets.get(i));
            out.writeBytes(name);
        }
        int cdSize = out.size() - cdOffset;
        writeInt(out, 0x06054b50);
        writeShort(out, 0);
        writeShort(out, 0);
        writeShort(out, entries.size());
        writeShort(out, entries.size());
        writeInt(out, cdSize);
        writeInt(out, cdOffset);
        writeShort(out, 0);
        Files.write(file, out.toByteArray());
    }

    private static void writeInt(ByteArrayOutputStream out, int value) {
        out.write(value & 0xFF);
        out.write((value >>> 8) & 0xFF);
        out.write((value >>> 16) & 0xFF);
        out.write((value >>> 24) & 0xFF);
    }

    private static void writeShort(ByteArrayOutputStream out, int value) {
        out.write(value & 0xFF);
        out.write((value >>> 8) & 0xFF);
    }

    /**
     * 把 zip 里每个条目「声明」的解压后大小改成 {@code declaredSize}，内容一个字节都不动。
     *
     * <p>用来造 M3 的载荷：目录里写 64 字节、实际解出几 MB。只改 uncompressed size
     * （LFH +18/+22 与 CD +20/+24 里的后一个字段），压缩后大小保持真实，
     * 这样 {@code ZipFile} 仍然读得动，只是 {@code entry.getSize()} 撒谎。</p>
     */
    static void forgeUncompressedSize(Path zip, int declaredSize) throws IOException {
        byte[] bytes = Files.readAllBytes(zip);
        int eocd = -1;
        for (int i = bytes.length - 22; i >= 0; i--) {
            if ((bytes[i] & 0xFF) == 0x50 && (bytes[i + 1] & 0xFF) == 0x4b
                    && (bytes[i + 2] & 0xFF) == 0x05 && (bytes[i + 3] & 0xFF) == 0x06) {
                eocd = i;
                break;
            }
        }
        if (eocd < 0) {
            throw new IOException("找不到 EOCD: " + zip);
        }
        int cdOffset = readInt(bytes, eocd + 16);
        int entries = readShort(bytes, eocd + 10);
        int record = cdOffset;
        for (int i = 0; i < entries; i++) {
            if (readInt(bytes, record) != 0x02014b50) {
                throw new IOException("中央目录结构不对: " + zip);
            }
            writeInt(bytes, record + 24, declaredSize);
            int localOffset = readInt(bytes, record + 42);
            writeInt(bytes, localOffset + 22, declaredSize);
            int nameLen = readShort(bytes, record + 28);
            int extraLen = readShort(bytes, record + 30);
            int commentLen = readShort(bytes, record + 32);
            record += 46 + nameLen + extraLen + commentLen;
        }
        Files.write(zip, bytes);
    }

    private static int readInt(byte[] data, int offset) {
        return (data[offset] & 0xFF) | ((data[offset + 1] & 0xFF) << 8)
                | ((data[offset + 2] & 0xFF) << 16) | ((data[offset + 3] & 0xFF) << 24);
    }

    private static int readShort(byte[] data, int offset) {
        return (data[offset] & 0xFF) | ((data[offset + 1] & 0xFF) << 8);
    }

    private static void writeInt(byte[] data, int offset, int value) {
        data[offset] = (byte) (value & 0xFF);
        data[offset + 1] = (byte) ((value >>> 8) & 0xFF);
        data[offset + 2] = (byte) ((value >>> 16) & 0xFF);
        data[offset + 3] = (byte) ((value >>> 24) & 0xFF);
    }

    /** 给补丁包签名（就地写回包内的 hotfix.sig）。 */
    static void sign(Path zip, PrivateKey key) throws Exception {
        byte[] digest = HotfixDigest.compute(zip);
        byte[] signature = HotfixVerifier.sign(digest, key);
        LinkedHashMap<String, byte[]> entries = readZip(zip);
        entries.put(HotfixDigest.SIGNATURE_ENTRY, signature);
        Path temp = zip.resolveSibling(zip.getFileName() + ".signed");
        writeZip(temp.getParent(), temp.getFileName().toString(), entries);
        Files.move(temp, zip, StandardCopyOption.REPLACE_EXISTING);
    }

    static KeyPair keyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("Ed25519");
        return generator.generateKeyPair();
    }

    static String publicKeyBase64(PublicKey key) {
        return Base64.getEncoder().encodeToString(key.getEncoded());
    }

    /** 写公钥文件（默认 hotfix-keys.txt）。 */
    static void writeKeys(Path dataFolder, String... base64Keys) throws IOException {
        Files.createDirectories(dataFolder);
        String body = String.join("\n", base64Keys);
        Files.write(dataFolder.resolve("hotfix-keys.txt"), body.getBytes(StandardCharsets.UTF_8));
    }

    /** 造一个策略快照。 */
    static HotfixPolicy policy(Path dataFolder, HotfixPolicy.Level level, boolean enabled,
                                boolean loadOnStart) {
        YamlConfiguration config = new YamlConfiguration();
        config.set("hotfix.enabled", enabled);
        config.set("hotfix.load-on-start", loadOnStart);
        config.set("hotfix.level", level.name().toLowerCase(Locale.ROOT));
        return HotfixPolicy.from(config, dataFolder);
    }

    /** 目录联接（Windows）或符号链接（其它系统）。 */
    static boolean createDirectoryLink(Path link, Path target) {
        try {
            if (System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win")) {
                Process process = new ProcessBuilder("cmd", "/c", "mklink", "/J",
                        link.toString(), target.toString())
                        .redirectErrorStream(true)
                        .start();
                process.waitFor();
                return process.exitValue() == 0 && Files.exists(link);
            }
            Files.createSymbolicLink(link, target);
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    /** 文件级符号链接（Windows 上需要管理员权限，失败时返回 false）。 */
    static boolean createFileLink(Path link, Path target) {
        try {
            Files.createSymbolicLink(link, target);
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    /**
     * 假宿主：不依赖服务端，配置改动只落在内存里的 YamlConfiguration。
     */
    static final class FakeHost implements HotfixLoader.Host {
        private final Path dataFolder;
        private FileConfiguration config = new YamlConfiguration();
        final List<String> logs = new ArrayList<>();
        final List<String> warnings = new ArrayList<>();
        String version = "1.1.0";
        /** {@link #reloadRuntime()} 被调了几次（停服路径上必须一次都不涨）。 */
        int runtimeReloads;
        /** true 时 {@link #writeOverrides(Map)} 直接抛异常（测「一步失败不许拦住后面的关库」）。 */
        boolean failWrites;
        /** 非 null 时直接返回它，用来测「模块 enable() 抛异常」这条路径（M2）。 */
        HotfixModule forcedModule;

        FakeHost(Path dataFolder) throws IOException {
            this.dataFolder = dataFolder;
            Files.createDirectories(dataFolder);
        }

        @Override
        public Path dataFolder() {
            return dataFolder;
        }

        @Override
        public FileConfiguration config() {
            return config;
        }

        /**
         * 模拟 Bukkit 的 {@code reloadConfig()}：把配置对象<b>换成</b>从磁盘重读的新实例。
         *
         * <p>这正是 H1 的成因：旧对象里的覆盖随对象一起被丢掉。</p>
         */
        void swapConfig(YamlConfiguration disk) {
            this.config = disk;
        }

        @Override
        public void writeOverrides(Map<String, Object> overrides) {
            if (failWrites) {
                throw new IllegalStateException("模拟写配置失败");
            }
            if (overrides == null) {
                return;
            }
            for (Map.Entry<String, Object> entry : overrides.entrySet()) {
                config.set(entry.getKey(), entry.getValue());
            }
        }

        @Override
        public HotfixModule instantiateModule(String moduleName, java.net.URLClassLoader loader)
                throws Exception {
            if (forcedModule != null) {
                return forcedModule;
            }
            return HotfixLoader.Host.super.instantiateModule(moduleName, loader);
        }

        @Override
        public void reloadRuntime() {
            // 单测里没有运行时组件要重建，只记次数
            runtimeReloads++;
        }

        @Override
        public void log(String message) {
            logs.add(message);
        }

        @Override
        public void warn(String message) {
            warnings.add(message);
        }

        @Override
        public LiteBrawlPlugin plugin() {
            return null;
        }

        @Override
        public String pluginVersion() {
            return version;
        }
    }
}
