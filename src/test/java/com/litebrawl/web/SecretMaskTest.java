package com.litebrawl.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 敏感值掩码 / 还原。
 *
 * <p>审计 V5：原来整行重写（丢掉行内注释），还原时又按裸键名匹配，
 * 两个同名 password 会串值。现在按 YAML 路径匹配，只替换「值」这一段。</p>
 */
class SecretMaskTest {

    private static final String CONFIG = """
            web:
              bind: 127.0.0.1
              token: ""       # 首次启动自动生成，见文档
            storage:
              mysql:
                password: "s3cr3t"   # 生产库密码
                user: root
              backup:
                password: other
            """;

    @Test
    @DisplayName("掩码：值被替换，缩进和行内注释原样保留")
    void maskKeepsCommentsAndIndent() {
        String masked = WebConfigServer.maskSecrets(CONFIG);

        assertTrue(masked.contains("  token: ***       # 首次启动自动生成，见文档"),
                "token 行必须保留注释，实际输出:\n" + masked);
        assertTrue(masked.contains("    password: ***   # 生产库密码"),
                "password 行必须保留注释，实际输出:\n" + masked);
        assertFalse(masked.contains("s3cr3t"), "真实密码不能回显");
        // 非敏感行一字不动
        assertTrue(masked.contains("  bind: 127.0.0.1"));
        assertTrue(masked.contains("    user: root"));
    }

    @Test
    @DisplayName("还原：掩码换回真值，注释还是在")
    void restorePutsRealValueBackPerPath() {
        String masked = WebConfigServer.maskSecrets(CONFIG);
        String restored = WebConfigServer.restoreMaskedSecrets(masked, CONFIG);

        assertTrue(restored.contains("    password: \"s3cr3t\"   # 生产库密码"),
                "storage.mysql.password 必须还原成自己的值，实际输出:\n" + restored);
        assertTrue(restored.contains("    password: other"),
                "storage.backup.password 不能被 mysql 段的值串掉，实际输出:\n" + restored);
        assertTrue(restored.contains("  token: \"\"       # 首次启动自动生成，见文档"));
    }

    @Test
    @DisplayName("还原：用户主动改过的值不会被旧值覆盖")
    void restoreLeavesUserEditsAlone() {
        String edited = CONFIG.replace("\"s3cr3t\"", "\"newpass\"");
        String masked = WebConfigServer.maskSecrets(CONFIG);
        // 模拟：页面拿掩码，但 password 那一项被用户改成新值
        String body = masked.replace("    password: ***   # 生产库密码",
                "    password: newpass   # 生产库密码");

        String restored = WebConfigServer.restoreMaskedSecrets(body, CONFIG);
        assertTrue(restored.contains("    password: newpass"), "用户填的新值必须保留，实际输出:\n" + restored);
        assertFalse(restored.contains("s3cr3t"), "不能把旧密码写回去");
        assertEquals(CONFIG, WebConfigServer.restoreMaskedSecrets(masked, CONFIG),
                "原样提交掩码时应得到与原文完全一致的内容");
    }

    @Test
    @DisplayName("没有掩码时不做任何改写")
    void noMaskNoChange() {
        assertEquals(CONFIG, WebConfigServer.restoreMaskedSecrets(CONFIG, CONFIG));
    }

    @Test
    @DisplayName("注释行里出现的 password 不被当成配置项")
    void commentLinesAreIgnored() {
        String yaml = "# password: 明文示例\ntoken: \"abc\"\n";
        String masked = WebConfigServer.maskSecrets(yaml);
        assertTrue(masked.startsWith("# password: 明文示例"), "注释原样保留");
        assertTrue(masked.contains("token: ***"));
    }

    @Test
    @DisplayName("Host 校验只认字面量 IP，域名一律不当成本机（防 DNS rebinding）")
    void hostMustBeLiteralIp() {
        assertTrue(WebConfigServer.isLiteralIp("192.168.1.5"));
        assertTrue(WebConfigServer.isLiteralIp("127.0.0.1"));
        assertTrue(WebConfigServer.isLiteralIp("::1"));
        assertTrue(WebConfigServer.isLiteralIp("fe80::1"));
        // 域名即便解析到 127.0.0.1 也不能放行，否则 rebinding 防护形同虚设
        assertFalse(WebConfigServer.isLiteralIp("evil.example.com"));
        assertFalse(WebConfigServer.isLiteralIp("localhost"));
        assertFalse(WebConfigServer.isLiteralIp(""));
        assertFalse(WebConfigServer.isLiteralIp(null));
    }
}
