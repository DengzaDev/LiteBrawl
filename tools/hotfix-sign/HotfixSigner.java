/*
 * 热更新签名工具（开发期用，不进 jar）。
 *
 * 用法（先 mvn -o -B compile，把 target/classes 放进 classpath）：
 *
 *   java --class-path target/classes tools/hotfix-sign/HotfixSigner.java keygen [前缀]
 *   java --class-path target/classes tools/hotfix-sign/HotfixSigner.java sign   <补丁.hotfix> <私钥文件>
 *   java --class-path target/classes tools/hotfix-sign/HotfixSigner.java verify <补丁.hotfix> <公钥文件>
 *   java --class-path target/classes tools/hotfix-sign/HotfixSigner.java inspect <补丁.hotfix> [公钥文件]
 *
 * <p><b>摘要必须和插件算出来的一模一样</b>，所以这里直接调用插件自己的
 * {@link com.litebrawl.hotfix.HotfixDigest}，不复制第二份摘要逻辑。
 * 复制一份的话，两边只要差一个字节序，验签就会永远失败。</p>
 *
 * <p>签名本身用 JDK 原生的 Ed25519（RFC 8032，确定性签名），不依赖任何第三方库。</p>
 */
import com.litebrawl.hotfix.HotfixDigest;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Enumeration;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class HotfixSigner {

    private static final String SIGNATURE_ENTRY = HotfixDigest.SIGNATURE_ENTRY;

    private HotfixSigner() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            usage();
            System.exit(2);
            return;
        }
        String command = args[0];
        switch (command) {
            case "keygen":
                keygen(args);
                break;
            case "sign":
                sign(args);
                break;
            case "verify":
                verify(args);
                break;
            case "inspect":
                inspect(args);
                break;
            default:
                usage();
                System.exit(2);
        }
    }

    private static void usage() {
        System.out.println("热更新签名工具");
        System.out.println("  keygen  [前缀]              生成 Ed25519 密钥对（默认前缀 lb-signing）");
        System.out.println("  sign    <补丁.hotfix> <私钥>  给补丁签名，写入包内 hotfix.sig");
        System.out.println("  verify  <补丁.hotfix> <公钥>  只验签不修改");
        System.out.println("  inspect <补丁.hotfix> [公钥]  看包内容与摘要");
        System.out.println();
        System.out.println("跑之前先编译插件：mvn -o -B compile");
        System.out.println("摘要与插件共用同一份实现：com.litebrawl.hotfix.HotfixDigest");
    }

    // ---------------- keygen ----------------

    private static void keygen(String[] args) throws Exception {
        String prefix = args.length > 1 ? args[1] : "lb-signing";
        KeyPairGenerator generator = KeyPairGenerator.getInstance("Ed25519");
        KeyPair pair = generator.generateKeyPair();

        Path keyFile = Paths.get(prefix + ".key");
        Path pubFile = Paths.get(prefix + ".pub");

        Files.writeString(keyFile, toPem("PRIVATE KEY", pair.getPrivate().getEncoded()), StandardCharsets.UTF_8);
        String pubBase64 = Base64.getEncoder().encodeToString(pair.getPublic().getEncoded());
        Files.writeString(pubFile, pubBase64 + "\n", StandardCharsets.UTF_8);

        System.out.println("私钥: " + keyFile.toAbsolutePath() + "（绝对不要进服务器）");
        System.out.println("公钥: " + pubFile.toAbsolutePath());
        System.out.println("公钥内容（贴进 plugins/LiteBrawl/hotfix-keys.txt，一行一个）:");
        System.out.println(pubBase64);
        System.out.println("指纹: " + fingerprint(pair.getPublic()));
        System.out.println();
        System.out.println("提示：私钥可以用 openssl 打开 —— openssl pkey -in " + keyFile + " -pubout");
    }

    // ---------------- sign ----------------

    private static void sign(String[] args) throws Exception {
        if (args.length < 3) {
            System.out.println("用法: sign <补丁.hotfix> <私钥文件>");
            System.exit(2);
            return;
        }
        Path patch = Paths.get(args[1]);
        Path keyFile = Paths.get(args[2]);
        if (!Files.isRegularFile(patch)) {
            throw new IOException("补丁包不存在: " + patch);
        }
        PrivateKey privateKey = readPrivateKey(keyFile);
        // 关键：摘要交给插件自己的实现算
        byte[] digest = HotfixDigest.compute(patch);
        byte[] signature = signDigest(digest, privateKey);

        List<Entry> entries = readEntries(patch);
        Path temp = patch.resolveSibling(patch.getFileName() + ".signed");
        try (java.util.zip.ZipOutputStream out =
                     new java.util.zip.ZipOutputStream(Files.newOutputStream(temp))) {
            for (Entry entry : entries) {
                out.putNextEntry(new java.util.zip.ZipEntry(entry.name));
                out.write(entry.content);
                out.closeEntry();
            }
            out.putNextEntry(new java.util.zip.ZipEntry(SIGNATURE_ENTRY));
            out.write(signature);
            out.closeEntry();
        }
        Files.move(temp, patch, StandardCopyOption.REPLACE_EXISTING);

        System.out.println("已签名: " + patch.toAbsolutePath());
        System.out.println("摘要: " + HotfixDigest.toHex(digest));
        System.out.println("签名: " + signature.length + " 字节（Ed25519，包内 " + SIGNATURE_ENTRY + "）");
        if (args.length > 3) {
            System.out.println("签名者指纹: " + fingerprintFromFile(Paths.get(args[3])));
        } else {
            System.out.println("提示: 想看签名者指纹就再传一个公钥文件（sign <包> <私钥> <公钥>）");
        }
    }

    // ---------------- verify ----------------

    private static void verify(String[] args) throws Exception {
        if (args.length < 3) {
            System.out.println("用法: verify <补丁.hotfix> <公钥文件>");
            System.exit(2);
            return;
        }
        Path patch = Paths.get(args[1]);
        Path pubFile = Paths.get(args[2]);
        byte[] digest = HotfixDigest.compute(patch);
        byte[] signature = readSignature(patch);
        List<PublicKey> keys = readPublicKeys(pubFile);
        System.out.println("摘要: " + HotfixDigest.toHex(digest));
        for (PublicKey key : keys) {
            Signature verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(key);
            verifier.update(digest);
            if (verifier.verify(signature)) {
                System.out.println("验签通过，指纹: " + fingerprint(key));
                return;
            }
        }
        System.out.println("验签失败（试了 " + keys.size() + " 个公钥）");
        System.exit(1);
    }

    // ---------------- inspect ----------------

    private static void inspect(String[] args) throws Exception {
        if (args.length < 2) {
            System.out.println("用法: inspect <补丁.hotfix> [公钥文件]");
            System.exit(2);
            return;
        }
        Path patch = Paths.get(args[1]);
        System.out.println("补丁: " + patch.toAbsolutePath());
        for (Entry entry : readEntries(patch)) {
            System.out.println("  " + entry.name + "  (" + entry.content.length + " 字节)");
        }
        byte[] digest = HotfixDigest.compute(patch);
        System.out.println("摘要: " + HotfixDigest.toHex(digest));
        boolean signed;
        try {
            readSignature(patch);
            signed = true;
        } catch (IOException ex) {
            signed = false;
            System.out.println("没有 " + SIGNATURE_ENTRY + "（未签名）");
        }
        if (signed && args.length > 2) {
            verify(new String[]{"verify", args[1], args[2]});
        }
    }

    // ---------------- 底层工具 ----------------

    /** 包里的一个条目。 */
    private static final class Entry {
        private final String name;
        private final byte[] content;

        Entry(String name, byte[] content) {
            this.name = name;
            this.content = content;
        }
    }

    private static List<Entry> readEntries(Path zip) throws IOException {
        List<Entry> entries = new ArrayList<>();
        try (java.util.zip.ZipFile file = new java.util.zip.ZipFile(zip.toFile())) {
            Enumeration<? extends java.util.zip.ZipEntry> it = file.entries();
            while (it.hasMoreElements()) {
                java.util.zip.ZipEntry entry = it.nextElement();
                if (entry.isDirectory()) {
                    continue;
                }
                if (SIGNATURE_ENTRY.equals(entry.getName())) {
                    continue;
                }
                try (InputStream in = file.getInputStream(entry)) {
                    entries.add(new Entry(entry.getName(), in.readAllBytes()));
                }
            }
        }
        return entries;
    }

    private static byte[] readSignature(Path zip) throws IOException {
        byte[] raw;
        try (java.util.zip.ZipFile file = new java.util.zip.ZipFile(zip.toFile())) {
            java.util.zip.ZipEntry entry = file.getEntry(SIGNATURE_ENTRY);
            if (entry == null) {
                throw new IOException("缺少 " + SIGNATURE_ENTRY);
            }
            try (InputStream in = file.getInputStream(entry)) {
                raw = in.readAllBytes();
            }
        }
        if (raw.length == 64) {
            return raw;
        }
        try {
            byte[] decoded = Base64.getDecoder().decode(new String(raw, StandardCharsets.UTF_8).trim());
            if (decoded.length == 64) {
                return decoded;
            }
        } catch (IllegalArgumentException ignored) {
            // 落到下面那句报错
        }
        throw new IOException(SIGNATURE_ENTRY + " 既不是 64 字节原始签名，也不是合法的 Base64");
    }

    private static byte[] signDigest(byte[] digest, PrivateKey key) throws Exception {
        Signature signer = Signature.getInstance("Ed25519");
        signer.initSign(key);
        signer.update(digest);
        return signer.sign();
    }

    /** 读私钥：支持 PEM（带 BEGIN/END 头尾）与裸 base64 两种。 */
    private static PrivateKey readPrivateKey(Path file) throws Exception {
        String text = Files.readString(file, StandardCharsets.UTF_8);
        String body;
        if (text.contains("-----BEGIN")) {
            Matcher matcher = Pattern.compile(
                    "-----BEGIN[^-]*-----(.*?)-----END[^-]*-----", Pattern.DOTALL).matcher(text);
            if (!matcher.find()) {
                throw new IOException("私钥文件的 PEM 头尾不完整: " + file);
            }
            body = matcher.group(1).replaceAll("\\s", "");
        } else {
            body = text.replaceAll("\\s", "");
        }
        byte[] der = Base64.getDecoder().decode(body);
        return KeyFactory.getInstance("Ed25519").generatePrivate(new PKCS8EncodedKeySpec(der));
    }

    /** 读公钥文件：支持一行一个 base64，也支持 PEM 块。 */
    private static List<PublicKey> readPublicKeys(Path file) throws Exception {
        List<PublicKey> keys = new ArrayList<>();
        String text = Files.readString(file, StandardCharsets.UTF_8);
        if (text.contains("-----BEGIN")) {
            Matcher matcher = Pattern.compile(
                    "-----BEGIN[^-]*-----(.*?)-----END[^-]*-----", Pattern.DOTALL).matcher(text);
            while (matcher.find()) {
                keys.add(decodePublicKey(matcher.group(1).replaceAll("\\s", "")));
            }
            return keys;
        }
        for (String line : text.split("\\R")) {
            String body = line.replaceAll("\\s", "");
            if (!body.isEmpty()) {
                keys.add(decodePublicKey(body));
            }
        }
        return keys;
    }

    private static PublicKey decodePublicKey(String base64) throws Exception {
        byte[] der = Base64.getDecoder().decode(base64);
        return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(der));
    }

    /** 从私钥推出公钥在 JDK 里没有公开 API，所以指纹由公钥文件那边给。 */
    private static String fingerprintFromFile(Path publicKeyFile) {
        try {
            List<PublicKey> keys = readPublicKeys(publicKeyFile);
            return keys.isEmpty() ? "ed25519:unknown" : fingerprint(keys.get(0));
        } catch (Exception ex) {
            return "ed25519:unknown";
        }
    }

    /** 指纹：与插件的 HotfixVerifier.fingerprintOf 同一套算法。 */
    private static String fingerprint(PublicKey key) {
        if (key == null) {
            return "ed25519:unknown";
        }
        byte[] encoded = key.getEncoded();
        if (encoded == null || encoded.length < 32) {
            return "ed25519:unknown";
        }
        byte[] raw = java.util.Arrays.copyOfRange(encoded, encoded.length - 32, encoded.length);
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(raw);
            StringBuilder sb = new StringBuilder("ed25519:");
            for (int i = 0; i < 8; i++) {
                sb.append(String.format("%02x", hash[i]));
            }
            return sb.toString();
        } catch (Exception ex) {
            return "ed25519:unknown";
        }
    }

    private static String toPem(String label, byte[] der) {
        String base64 = Base64.getEncoder().encodeToString(der);
        StringBuilder sb = new StringBuilder();
        sb.append("-----BEGIN ").append(label).append("-----\n");
        for (int i = 0; i < base64.length(); i += 64) {
            sb.append(base64, i, Math.min(i + 64, base64.length())).append('\n');
        }
        sb.append("-----END ").append(label).append("-----\n");
        return sb.toString();
    }
}
