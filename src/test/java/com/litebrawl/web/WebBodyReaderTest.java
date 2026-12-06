package com.litebrawl.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 请求体读取：必须按 {@code Content-Length} 读满，读不满就整份拒绝。
 *
 * <p>D1 之外的另一个"丢数据"问题（审计 V4）：原来用 {@code available() > 0} 判断流结束，
 * 网络停顿 1 秒就会被当成 EOF，半份 YAML 会被当成完整正文写进 config.yml。</p>
 */
class WebBodyReaderTest {

    private static final int MAX = 1024 * 1024;

    private static InputStream stream(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("长度一致：原样读完")
    void exactLengthIsReturned() throws Exception {
        String body = "prefix: hi\nweb:\n  token: abc\n";
        byte[] read = WebConfigServer.readExactly(stream(body), body.length(), MAX, 0L);
        assertArrayEquals(body.getBytes(StandardCharsets.UTF_8), read);
    }

    @Test
    @DisplayName("长度不符（被截断）：返回 null，绝不把半份正文交出去")
    void truncatedBodyIsRejected() throws Exception {
        // 声称 100 字节，实际只有 10 字节
        assertNull(WebConfigServer.readExactly(stream("0123456789"), 100L, MAX, 0L));
    }

    @Test
    @DisplayName("声明长度超过上限：直接拒绝")
    void oversizedDeclarationIsRejected() throws Exception {
        assertNull(WebConfigServer.readExactly(stream("x"), MAX + 1L, MAX, 0L));
    }

    @Test
    @DisplayName("没有 Content-Length：读到 EOF 为止")
    void missingLengthReadsUntilEof() throws Exception {
        byte[] read = WebConfigServer.readExactly(stream("abc"), -1L, MAX, 0L);
        assertArrayEquals("abc".getBytes(StandardCharsets.UTF_8), read);
    }

    @Test
    @DisplayName("实际正文超过上限：拒绝")
    void oversizedStreamIsRejected() throws Exception {
        assertNull(WebConfigServer.readExactly(stream("0123456789"), -1L, 5, 0L));
    }

    @Test
    @DisplayName("空正文：返回空数组而不是 null")
    void emptyBodyIsEmptyArray() throws Exception {
        byte[] read = WebConfigServer.readExactly(stream(""), 0L, MAX, 0L);
        assertEquals(0, read.length);
    }

    @Test
    @DisplayName("已经超时：不读直接拒绝")
    void expiredDeadlineIsRejected() throws Exception {
        assertNull(WebConfigServer.readExactly(stream("abc"), 3L, MAX, System.nanoTime() - 1_000_000L));
    }
}
