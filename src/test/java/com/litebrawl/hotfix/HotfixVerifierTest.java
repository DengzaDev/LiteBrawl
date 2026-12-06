package com.litebrawl.hotfix;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.util.Base64;
import java.util.LinkedHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验签与完整性。
 *
 * <p>覆盖设计文档 §8.3 的用例 1–8 与 10：签名正确、改一个字节就失败、摘要未覆盖的额外
 * {@code .class}、缺签名、没配公钥、非法公钥、多公钥、Base64 与裸签名、跨工具一致性。</p>
 */
class HotfixVerifierTest {

    private static LinkedHashMap<String, byte[]> simplePatch(String id) {
        LinkedHashMap<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("hotfix.yml", HotfixTestSupport.utf8("id: " + id + "\napi: 2\ndescription: test\n"));
        return entries;
    }

    private static HotfixPolicy policyWithKeys(Path dataFolder, HotfixPolicy.Level level,
                                               String... publicKeys) throws Exception {
        if (publicKeys.length > 0) {
            HotfixTestSupport.writeKeys(dataFolder, publicKeys);
        }
        YamlConfiguration config = new YamlConfiguration();
        config.set("hotfix.enabled", true);
        config.set("hotfix.level", level.name().toLowerCase(java.util.Locale.ROOT));
        return HotfixPolicy.from(config, dataFolder);
    }

    @Test
    @DisplayName("签名正确 → 验签通过并给出指纹")
    void validSignaturePasses(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        KeyPair pair = HotfixTestSupport.keyPair();
        HotfixPolicy policy = policyWithKeys(data, HotfixPolicy.Level.BALANCED,
                HotfixTestSupport.publicKeyBase64(pair.getPublic()));

        Path patch = HotfixTestSupport.writeZip(temp, "ok.hotfix", simplePatch("ok"));
        HotfixTestSupport.sign(patch, pair.getPrivate());

        HotfixVerifier.Result result = new HotfixVerifier(policy).verify(patch);
        assertTrue(result.ok(), "应验签通过，实际: " + result.error());
        assertTrue(result.checked());
        assertEquals(HotfixVerifier.fingerprintOf(pair.getPublic()), result.fingerprint());
    }

    @Test
    @DisplayName("改 manifest 一个字节 → 验签失败")
    void tamperedManifestFails(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        KeyPair pair = HotfixTestSupport.keyPair();
        HotfixPolicy policy = policyWithKeys(data, HotfixPolicy.Level.BALANCED,
                HotfixTestSupport.publicKeyBase64(pair.getPublic()));

        Path patch = HotfixTestSupport.writeZip(temp, "tampered.hotfix", simplePatch("ok"));
        HotfixTestSupport.sign(patch, pair.getPrivate());

        // 改一个字节（描述里的 o → 0），签名保持原样
        LinkedHashMap<String, byte[]> entries = HotfixTestSupport.readZip(patch);
        entries.put("hotfix.yml", HotfixTestSupport.utf8("id: ok\napi: 2\ndescription: t0st\n"));
        Path tampered = HotfixTestSupport.writeZip(temp, "tampered2.hotfix", entries);

        HotfixVerifier.Result result = new HotfixVerifier(policy).verify(tampered);
        assertFalse(result.ok());
        assertTrue(result.error().contains("签名校验失败"), "实际: " + result.error());
    }

    @Test
    @DisplayName("摘要未覆盖的额外 .class → 验签失败")
    void extraClassBreaksSignature(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        KeyPair pair = HotfixTestSupport.keyPair();
        HotfixPolicy policy = policyWithKeys(data, HotfixPolicy.Level.BALANCED,
                HotfixTestSupport.publicKeyBase64(pair.getPublic()));

        Path patch = HotfixTestSupport.writeZip(temp, "signed.hotfix", simplePatch("ok"));
        HotfixTestSupport.sign(patch, pair.getPrivate());

        // 往包里塞一个额外的 class（签名保持原样）
        LinkedHashMap<String, byte[]> entries = HotfixTestSupport.readZip(patch);
        entries.put("classes/Sneaky.class", new byte[]{(byte) 0xCA, (byte) 0xFE});
        Path tampered = HotfixTestSupport.writeZip(temp, "sneaky.hotfix", entries);

        HotfixVerifier.Result result = new HotfixVerifier(policy).verify(tampered);
        assertFalse(result.ok(), "摘要覆盖全部条目，多一个 class 必须验签失败");
    }

    @Test
    @DisplayName("缺 hotfix.sig 且要求签名 → 拒绝")
    void missingSignatureIsRejected(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        KeyPair pair = HotfixTestSupport.keyPair();
        HotfixPolicy policy = policyWithKeys(data, HotfixPolicy.Level.BALANCED,
                HotfixTestSupport.publicKeyBase64(pair.getPublic()));

        Path patch = HotfixTestSupport.writeZip(temp, "unsigned.hotfix", simplePatch("ok"));

        HotfixVerifier.Result result = new HotfixVerifier(policy).verify(patch);
        assertFalse(result.ok());
        assertTrue(result.error().contains("hotfix.sig"), "实际: " + result.error());
    }

    @Test
    @DisplayName("没有配置任何公钥 → 拒绝并说明原因")
    void withoutTrustedKeysEverythingIsRejected(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        HotfixPolicy policy = policyWithKeys(data, HotfixPolicy.Level.BALANCED);

        Path patch = HotfixTestSupport.writeZip(temp, "unsigned.hotfix", simplePatch("ok"));
        HotfixVerifier.Result result = new HotfixVerifier(policy).verify(patch);

        assertFalse(result.ok());
        assertTrue(result.error().contains("没有配置任何公钥"), "实际: " + result.error());
        assertTrue(policy.trustedKeyIds().isEmpty());
    }

    @Test
    @DisplayName("公钥格式非法 → 忽略这一条并告警，不影响其它公钥")
    void invalidKeyIsIgnoredButOthersStillWork(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        KeyPair pair = HotfixTestSupport.keyPair();
        HotfixPolicy policy = policyWithKeys(data, HotfixPolicy.Level.BALANCED,
                "这不是base64!!",
                Base64.getEncoder().encodeToString("not a key".getBytes(StandardCharsets.UTF_8)),
                HotfixTestSupport.publicKeyBase64(pair.getPublic()));

        assertEquals(1, policy.trustedKeyIds().size(), "只有那条合法公钥该被收下");
        assertTrue(policy.warnings().stream().anyMatch(w -> w.contains("不是合法的 Ed25519 公钥")),
                "应当有告警，实际: " + policy.warnings());

        Path patch = HotfixTestSupport.writeZip(temp, "ok.hotfix", simplePatch("ok"));
        HotfixTestSupport.sign(patch, pair.getPrivate());
        HotfixVerifier.Result result = new HotfixVerifier(policy).verify(patch);
        assertTrue(result.ok(), "合法公钥仍然应该能验过，实际: " + result.error());
    }

    @Test
    @DisplayName("多公钥：任意一个验过即可")
    void anyTrustedKeyIsEnough(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        KeyPair signer = HotfixTestSupport.keyPair();
        KeyPair other = HotfixTestSupport.keyPair();
        HotfixPolicy policy = policyWithKeys(data, HotfixPolicy.Level.BALANCED,
                HotfixTestSupport.publicKeyBase64(other.getPublic()),
                HotfixTestSupport.publicKeyBase64(signer.getPublic()));

        assertEquals(2, policy.trustedKeyIds().size());

        Path patch = HotfixTestSupport.writeZip(temp, "ok.hotfix", simplePatch("ok"));
        HotfixTestSupport.sign(patch, signer.getPrivate());

        HotfixVerifier.Result result = new HotfixVerifier(policy).verify(patch);
        assertTrue(result.ok());
        assertEquals(HotfixVerifier.fingerprintOf(signer.getPublic()), result.fingerprint());
    }

    @Test
    @DisplayName("hotfix.sig 是 Base64 文本与裸 64 字节都能验过")
    void signatureMayBeBase64OrRaw(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        KeyPair pair = HotfixTestSupport.keyPair();
        HotfixPolicy policy = policyWithKeys(data, HotfixPolicy.Level.BALANCED,
                HotfixTestSupport.publicKeyBase64(pair.getPublic()));

        // 裸 64 字节
        Path raw = HotfixTestSupport.writeZip(temp, "raw.hotfix", simplePatch("raw"));
        HotfixTestSupport.sign(raw, pair.getPrivate());
        assertTrue(new HotfixVerifier(policy).verify(raw).ok());

        // Base64 文本
        LinkedHashMap<String, byte[]> entries = HotfixTestSupport.readZip(raw);
        byte[] signature = entries.get(HotfixDigest.SIGNATURE_ENTRY);
        entries.put(HotfixDigest.SIGNATURE_ENTRY,
                Base64.getEncoder().encodeToString(signature).getBytes(StandardCharsets.UTF_8));
        Path encoded = HotfixTestSupport.writeZip(temp, "b64.hotfix", entries);
        assertTrue(new HotfixVerifier(policy).verify(encoded).ok());
    }

    @Test
    @DisplayName("permissive 档跳过验签")
    void permissiveSkipsVerification(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        HotfixPolicy policy = policyWithKeys(data, HotfixPolicy.Level.PERMISSIVE);
        Path patch = HotfixTestSupport.writeZip(temp, "unsigned.hotfix", simplePatch("ok"));

        HotfixVerifier.Result result = new HotfixVerifier(policy).verify(patch);
        assertTrue(result.ok());
        assertFalse(result.checked(), "permissive 档不做验签");
    }

    @Test
    @DisplayName("跨工具一致性：用 HotfixSigner 签出来的包，插件能验过")
    void signerToolProducesVerifiablePackage(@TempDir Path temp) throws Exception {
        Path data = temp.resolve("data");
        KeyPair pair = HotfixTestSupport.keyPair();
        HotfixPolicy policy = policyWithKeys(data, HotfixPolicy.Level.BALANCED,
                HotfixTestSupport.publicKeyBase64(pair.getPublic()));

        Path patch = HotfixTestSupport.writeZip(temp, "tool.hotfix", simplePatch("tool"));

        // 私钥写成 PEM，交给签名工具
        Path keyFile = temp.resolve("signing.key");
        writePrivateKeyPem(keyFile, pair.getPrivate());

        // 用另一个 JVM 跑 tools/hotfix-sign/HotfixSigner.java（它调用插件自己的 HotfixDigest）
        Path tool = Path.of("tools", "hotfix-sign", "HotfixSigner.java");
        assertTrue(Files.isRegularFile(tool), "找不到签名工具: " + tool.toAbsolutePath());
        Path java = Path.of(System.getProperty("java.home"), "bin", "java");
        Process process = new ProcessBuilder(
                java.toString(),
                "--class-path", System.getProperty("java.class.path"),
                tool.toString(),
                "sign", patch.toString(), keyFile.toString())
                .redirectErrorStream(true)
                .start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int exit = process.waitFor();
        assertEquals(0, exit, "签名工具执行失败:\n" + output);

        HotfixVerifier.Result result = new HotfixVerifier(policy).verify(patch);
        assertTrue(result.ok(), "工具签出来的包插件必须能验过，实际: " + result.error());
        assertEquals(HotfixVerifier.fingerprintOf(pair.getPublic()), result.fingerprint());
        assertNotNull(result.fingerprint());
    }

    /** 把私钥写成 PEM（PKCS#8），签名工具与 openssl 都认这个格式。 */
    private static void writePrivateKeyPem(Path file, PrivateKey key) throws Exception {
        String base64 = Base64.getEncoder().encodeToString(key.getEncoded());
        StringBuilder sb = new StringBuilder("-----BEGIN PRIVATE KEY-----\n");
        for (int i = 0; i < base64.length(); i += 64) {
            sb.append(base64, i, Math.min(i + 64, base64.length())).append('\n');
        }
        sb.append("-----END PRIVATE KEY-----\n");
        Files.writeString(file, sb.toString(), StandardCharsets.UTF_8);
    }
}
