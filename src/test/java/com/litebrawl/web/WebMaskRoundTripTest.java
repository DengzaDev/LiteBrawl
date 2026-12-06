package com.litebrawl.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R1：网页保存 config.yml 时，掩码必须先还原成磁盘上的真值。
 *
 * <p>原状：{@code /api/config} 的保存（{@code handleSave}）只校验 YAML 就
 * {@code writeAtomically}，没有调 {@code restoreMaskedSecrets}（而 {@code /api/file}
 * 那条路调了）。管理员在网页上改任意一行保存，口令就变成字面量 {@code ***}：
 * {@code web.token} 立刻降级成 3 个字符，MySQL 密码变成 {@code ***}，
 * 下次冷重启插件连不上库直接自禁。</p>
 */
class WebMaskRoundTripTest {

    private static final String CONFIG = """
            web:
              bind: 127.0.0.1
              token: s3cr3t-token
            storage:
              mysql:
                host: 127.0.0.1
                password: "s3cr3t-pw"
                user: root
            """;

    private static File writeConfig(Path dir, String content) throws Exception {
        Path file = dir.resolve("config.yml");
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return file.toFile();
    }

    @Test
    @DisplayName("R1：掩码 → 保存 → 磁盘上的 token/密码仍是原值")
    void maskedBodySavesRealSecrets(@TempDir Path dir) throws Exception {
        File file = writeConfig(dir, CONFIG);
        String masked = WebConfigServer.maskSecrets(CONFIG);
        assertTrue(masked.contains("token: ***"), "页面上应当显示掩码，实际:\n" + masked);

        // 走保存路径：还原 → 原子落盘
        String body = WebConfigServer.prepareSaveBody(masked, file);
        WebConfigServer.writeAtomically(file, body);

        String onDisk = Files.readString(file.toPath(), StandardCharsets.UTF_8);
        assertTrue(onDisk.contains("token: s3cr3t-token"),
                "token 必须还原成原值，实际:\n" + onDisk);
        assertTrue(onDisk.contains("password: \"s3cr3t-pw\""),
                "MySQL 密码必须还原成原值，实际:\n" + onDisk);
        assertFalse(onDisk.contains("***"), "磁盘上不能留下掩码，实际:\n" + onDisk);
    }

    @Test
    @DisplayName("R1：用户确实改了密码时，新值必须写进磁盘")
    void userEditedSecretIsPersisted(@TempDir Path dir) throws Exception {
        File file = writeConfig(dir, CONFIG);
        String masked = WebConfigServer.maskSecrets(CONFIG);
        // 管理员在页面上把密码改成新值（不再是 ***）
        String edited = masked.replace("password: ***", "password: newpass");

        String body = WebConfigServer.prepareSaveBody(edited, file);
        WebConfigServer.writeAtomically(file, body);

        String onDisk = Files.readString(file.toPath(), StandardCharsets.UTF_8);
        assertTrue(onDisk.contains("password: newpass"),
                "用户改的新密码必须落盘，实际:\n" + onDisk);
        assertFalse(onDisk.contains("s3cr3t-pw"), "不能把旧密码写回去，实际:\n" + onDisk);
        // 没改的那一项仍然保持原值
        assertTrue(onDisk.contains("token: s3cr3t-token"), "没改的 token 不能被掩码覆盖");
    }

    @Test
    @DisplayName("R1：原样提交掩码时，磁盘内容与原文逐字相同")
    void untouchedMaskRoundTripsExactly(@TempDir Path dir) throws Exception {
        File file = writeConfig(dir, CONFIG);
        String masked = WebConfigServer.maskSecrets(CONFIG);

        String body = WebConfigServer.prepareSaveBody(masked, file);

        assertEquals(CONFIG, body, "掩码原样提交必须还原成与磁盘完全一致的内容");
    }

    @Test
    @DisplayName("R1：文件读不出来时不还原（不凭空造值，也不丢用户改动）")
    void missingOriginalKeepsUserBody(@TempDir Path dir) {
        File missing = new File(dir.toFile(), "not-there.yml");
        String body = "web:\n  token: whatever\n";
        assertEquals(body, WebConfigServer.prepareSaveBody(body, missing),
                "读不到原文件时原样使用用户提交的内容");
    }
}
