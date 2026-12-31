package com.litebrawl.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WebBodyReaderTest {

    @Test
    @DisplayName("声明长度：必须原样读取完整正文")
    void readsDeclaredLength() throws Exception {
        byte[] body = "path=value&second=2".getBytes(StandardCharsets.UTF_8);
        assertArrayEquals(body, WebConfigServer.readBodyBytes(
                new ByteArrayInputStream(body), body.length));
    }

    @Test
    @DisplayName("连接提前结束：返回已收到部分，由调用方按长度不符拒绝")
    void reportsTruncatedBodyByLengthMismatch() throws Exception {
        byte[] partial = "path=val".getBytes(StandardCharsets.UTF_8);
        byte[] read = WebConfigServer.readBodyBytes(new ByteArrayInputStream(partial), 100);
        assertEquals(partial.length, read.length);
    }

    @Test
    @DisplayName("无 Content-Length：仍可读取到 EOF")
    void readsUntilEofWhenLengthMissing() throws Exception {
        byte[] body = "a=1&b=2".getBytes(StandardCharsets.UTF_8);
        assertArrayEquals(body, WebConfigServer.readBodyBytes(
                new ByteArrayInputStream(body), -1));
    }

    @Test
    @DisplayName("超过上限：抛出专用异常而不是把截断内容当成功")
    void rejectsOversizedBody() {
        byte[] body = new byte[1024 * 1024 + 1];
        assertThrows(WebConfigServer.BodyTooLargeException.class,
                () -> WebConfigServer.readBodyBytes(new ByteArrayInputStream(body), -1));
    }

    @Test
    void boundsLinkFormsEvenWithoutDeclaredLength() throws Exception {
        byte[] form = "code=012345".getBytes(StandardCharsets.UTF_8);
        assertArrayEquals(form, WebConfigServer.readBodyBytes(new ByteArrayInputStream(form), -1, 64));
        assertThrows(WebConfigServer.BodyTooLargeException.class, () ->
                WebConfigServer.readBodyBytes(new ByteArrayInputStream(new byte[65]), -1, 64));
    }

    @Test
    @DisplayName("原子保存：写入后目标内容正确且不残留临时文件")
    void writesAtomically(@TempDir Path dir) throws Exception {
        Path target = dir.resolve("config.yml");
        WebConfigServer.writeAtomically(target.toFile(), "test: true\n");

        assertEquals("test: true\n", Files.readString(target, StandardCharsets.UTF_8));
        try (var files = Files.list(dir)) {
            assertEquals(1L, files.count());
        }
    }

    @Test
    @DisplayName("敏感字段掩码保留行内注释，保存时只还原值")
    void secretMaskPreservesComments(@TempDir Path dir) throws Exception {
        String original = "password: \"a#b\" # database password\n"
                + "normal: keep\n";
        Path target = dir.resolve("config.yml");
        Files.writeString(target, original, StandardCharsets.UTF_8);

        String masked = WebConfigServer.maskSecrets(original);
        assertTrue(masked.contains("password: *** # database password"));
        assertFalse(masked.contains("a#b"));

        String restored = WebConfigServer.restoreMaskedSecrets(masked, target.toFile());
        assertEquals(original, restored);
    }
}
