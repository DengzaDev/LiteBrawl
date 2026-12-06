package com.litebrawl.hotfix;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.util.Base64;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 补丁包的 Ed25519 验签。
 *
 * <p>验签对象是 {@link HotfixDigest} 算出的那 32 字节摘要 D，签名本身存放在包内的
 * {@code hotfix.sig}（裸 64 字节二进制，或它的 Base64 文本，两种都能读）。</p>
 *
 * <p>公钥来自插件数据目录下的公钥文件，<b>不放 config.yml</b>——config.yml 在网页面板的可编辑白名单里，
 * 公钥放进去等于把「网页写权限」变成「签名权限」。</p>
 *
 * <p>多公钥时任意一个验过即可（轮换密钥时新旧公钥可以并存）。</p>
 */
public final class HotfixVerifier {

    /** 验签结果。 */
    public static final class Result {
        private final boolean ok;
        private final boolean checked;
        private final String fingerprint;
        private final String error;

        private Result(boolean ok, boolean checked, String fingerprint, String error) {
            this.ok = ok;
            this.checked = checked;
            this.fingerprint = fingerprint;
            this.error = error;
        }

        static Result passed(String fingerprint) {
            return new Result(true, true, fingerprint, null);
        }

        static Result skipped(String reason) {
            return new Result(true, false, "", reason);
        }

        static Result failed(String error) {
            return new Result(false, false, "", error);
        }

        /** 是否放行。 */
        public boolean ok() {
            return ok;
        }

        /** 是否真的做过验签（permissive 档下为 false）。 */
        public boolean checked() {
            return checked;
        }

        /** 验过的公钥指纹；没验签时为空串。 */
        public String fingerprint() {
            return fingerprint == null ? "" : fingerprint;
        }

        /** 失败原因；成功时为 null。 */
        public String error() {
            return error;
        }
    }

    private final HotfixPolicy policy;

    public HotfixVerifier(HotfixPolicy policy) {
        this.policy = policy;
    }

    /**
     * 校验一个补丁包。
     *
     * <p>strict / balanced 档：必须验签通过。permissive 档：跳过验签（返回 ok，但 checked=false）。</p>
     */
    public Result verify(Path zip) {
        if (policy == null) {
            return Result.failed("没有策略快照，无法验签");
        }
        if (!policy.requireSignature()) {
            return Result.skipped("permissive 档不验签");
        }
        List<HotfixPolicy.TrustedKey> keys = policy.publicKeys();
        if (keys.isEmpty()) {
            return Result.failed("热更新已启用但没有配置任何公钥，热更新不可用");
        }

        byte[] digest;
        try {
            digest = HotfixDigest.compute(zip);
        } catch (IOException ex) {
            return Result.failed("摘要计算失败: " + ex.getMessage());
        }

        byte[] signature;
        try {
            signature = readSignature(zip);
        } catch (IOException ex) {
            return Result.failed(ex.getMessage());
        }

        for (HotfixPolicy.TrustedKey key : keys) {
            try {
                Signature verifier = Signature.getInstance("Ed25519");
                verifier.initVerify(key.key());
                verifier.update(digest);
                if (verifier.verify(signature)) {
                    return Result.passed(key.fingerprint());
                }
            } catch (GeneralSecurityException ex) {
                return Result.failed("验签过程出错: " + ex.getMessage());
            }
        }
        return Result.failed("签名校验失败（已试 " + keys.size() + " 个公钥，均不匹配）");
    }

    /**
     * 从包里读签名。
     *
     * <p>接受裸 64 字节二进制，也接受 Base64 文本（读到的是 ASCII 文本就按 Base64 解）。</p>
     */
    public static byte[] readSignature(Path zip) throws IOException {
        byte[] raw;
        try (ZipFile file = new ZipFile(zip.toFile())) {
            ZipEntry entry = file.getEntry(HotfixDigest.SIGNATURE_ENTRY);
            if (entry == null) {
                throw new IOException("缺少 " + HotfixDigest.SIGNATURE_ENTRY + "（本档位要求补丁必须签名）");
            }
            try (InputStream in = file.getInputStream(entry)) {
                raw = in.readAllBytes();
            }
        }
        return decodeSignature(raw);
    }

    /** 签名体解码：64 字节原始二进制，或它的 Base64 文本。 */
    public static byte[] decodeSignature(byte[] raw) throws IOException {
        if (raw == null || raw.length == 0) {
            throw new IOException("签名文件是空的");
        }
        if (raw.length == 64) {
            return raw;
        }
        String text = new String(raw, StandardCharsets.UTF_8).trim();
        try {
            byte[] decoded = Base64.getDecoder().decode(text);
            if (decoded.length == 64) {
                return decoded;
            }
            throw new IOException("hotfix.sig 的 Base64 解出来是 " + decoded.length + " 字节，不是 64 字节");
        } catch (IllegalArgumentException ex) {
            throw new IOException("hotfix.sig 既不是 64 字节原始签名，也不是合法的 Base64 文本");
        }
    }

    /**
     * 指纹：Ed25519 公钥原始 32 字节的 SHA-256 前 8 字节，形如 {@code ed25519:a1b2c3d4e5f60718}。
     *
     * <p>Ed25519 的 SubjectPublicKeyInfo 固定 44 字节（12 字节头 + 32 字节原始公钥），
     * 所以直接取尾部 32 字节就是原始公钥。</p>
     *
     * <p>签名工具也调这个方法，保证「工具打印的指纹」与「服务器日志里的指纹」一致。</p>
     */
    public static String fingerprintOf(PublicKey key) {
        byte[] encoded = key == null ? null : key.getEncoded();
        if (encoded == null || encoded.length < 32) {
            return "ed25519:unknown";
        }
        byte[] raw = java.util.Arrays.copyOfRange(encoded, encoded.length - 32, encoded.length);
        try {
            byte[] hash = java.security.MessageDigest.getInstance("SHA-256").digest(raw);
            StringBuilder sb = new StringBuilder("ed25519:");
            for (int i = 0; i < 8; i++) {
                sb.append(String.format("%02x", hash[i]));
            }
            return sb.toString();
        } catch (Exception ex) {
            return "ed25519:unknown";
        }
    }

    /**
     * 对摘要做 Ed25519 签名（签名工具用；插件侧只在验签方向上用它）。
     *
     * <p>JDK 的 Ed25519 实现是确定性的（RFC 8032），同样的摘要 + 同样的私钥永远得到同样的 64 字节。</p>
     */
    public static byte[] sign(byte[] digest, PrivateKey privateKey) throws GeneralSecurityException {
        Signature signer = Signature.getInstance("Ed25519");
        signer.initSign(privateKey);
        signer.update(digest);
        return signer.sign();
    }
}
