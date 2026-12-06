package com.litebrawl.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * N10 / N14：网页后台的限速键与请求体长度判据。
 *
 * <p>N10：限速桶原来只用 {@code remoteAddress}。反代后面所有请求的来源都是反代自己
 * （127.0.0.1），一个人打满就把全服玩家一起 429。可信反代时要改用
 * {@code X-Forwarded-For} 的最后一跳。</p>
 *
 * <p>N14：没有 {@code Content-Length} 的请求体（chunked）会把 HTTP 线程永久卡住，
 * 4 个线程全卡就等于面板失联，所以必须一律拒收。</p>
 */
class WebRateLimitAndBodyTest {

    @Test
    @DisplayName("N10：不在可信反代后面时，限速键就是连接来源地址")
    void directConnectionUsesRemoteAddress() {
        assertEquals("203.0.113.9",
                WebConfigServer.rateLimitKey("203.0.113.9", false, "1.2.3.4"));
        assertEquals("127.0.0.1",
                WebConfigServer.rateLimitKey("127.0.0.1", false, null));
    }

    @Test
    @DisplayName("N10：可信反代时取 X-Forwarded-For 的最后一跳（真实客户端）")
    void trustedProxyUsesLastForwardedHop() {
        assertEquals("198.51.100.7",
                WebConfigServer.rateLimitKey("127.0.0.1", true, "198.51.100.7"));
        // 客户端伪造的前置跳不能污染限速桶：反代追加的那一跳才是真的
        assertEquals("198.51.100.7",
                WebConfigServer.rateLimitKey("127.0.0.1", true, "10.0.0.1, 198.51.100.7"));
        // 末尾是空白时继续往前找
        assertEquals("198.51.100.7",
                WebConfigServer.rateLimitKey("127.0.0.1", true, "198.51.100.7, "));
    }

    @Test
    @DisplayName("N10：可信反代但没有 XFF 头时退回连接来源地址")
    void trustedProxyWithoutHeaderFallsBack() {
        assertEquals("127.0.0.1",
                WebConfigServer.rateLimitKey("127.0.0.1", true, null));
        assertEquals("127.0.0.1",
                WebConfigServer.rateLimitKey("127.0.0.1", true, "   "));
    }

    @Test
    @DisplayName("N10：不可信来源伪造的 XFF 一律不采信")
    void untrustedForwardedHeaderIsIgnored() {
        assertEquals("127.0.0.1",
                WebConfigServer.rateLimitKey("127.0.0.1", false, "198.51.100.7"));
    }

    @Test
    @DisplayName("N14：没有声明长度（chunked）的请求体一律拒收")
    void missingContentLengthIsRejected() {
        assertFalse(WebConfigServer.acceptableBodyLength(-1), "chunked 正文必须拒收");
        assertFalse(WebConfigServer.acceptableBodyLength(-2), "非法的 Content-Length 必须拒收");
    }

    @Test
    @DisplayName("N14：声明了长度且在上限内才接受")
    void declaredLengthWithinLimitIsAccepted() {
        assertTrue(WebConfigServer.acceptableBodyLength(0));
        assertTrue(WebConfigServer.acceptableBodyLength(1024));
        assertFalse(WebConfigServer.acceptableBodyLength(1024L * 1024L + 1), "超过 1 MB 必须拒收");
    }
}
