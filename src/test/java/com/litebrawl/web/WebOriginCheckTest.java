package com.litebrawl.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * N6：写操作的 Origin 校验从"只认回环"改成"与本次请求同源"。
 *
 * <p>原状：{@code requirePost} 把 Origin 前缀钉死在
 * {@code http://127.0.0.1|localhost|[::1]|0.0.0.0}，于是按 V2 的说明配好
 * {@code bind: 0.0.0.0} + {@code web.allowed-hosts} 之后，GET 能开面板、所有 POST 一律 403。</p>
 *
 * <p>这里覆盖同源的三个判据（同源精确匹配 / allowed-hosts 精确到端口 / allowed-hosts 只写主机名），
 * 以及必须继续拒绝的跨站来源。</p>
 */
class WebOriginCheckTest {

    private static final List<String> NO_ALLOWED = List.of();

    @Test
    @DisplayName("本机面板：Origin 与 Host 完全一致 → 放行")
    void loopbackSameOrigin() {
        assertTrue(WebConfigServer.originAllowed("http://127.0.0.1:8787", "127.0.0.1:8787", "http", NO_ALLOWED));
        assertTrue(WebConfigServer.originAllowed("http://localhost:8787", "localhost:8787", "http", NO_ALLOWED));
        assertTrue(WebConfigServer.originAllowed("http://[::1]:8787", "[::1]:8787", "http", NO_ALLOWED));
    }

    @Test
    @DisplayName("远程场景：bind 0.0.0.0 + allowed-hosts 配域名 → 写操作放行")
    void remoteDomainSameOrigin() {
        // 浏览器地址栏是 http://panel.example.com:8787，所以 Host 与 Origin 完全一致
        assertTrue(WebConfigServer.originAllowed("http://panel.example.com:8787",
                "panel.example.com:8787", "http", List.of("panel.example.com")),
                "同源精确匹配就该放行，否则远程面板只能看不能改");
        // 局域网 IP 直连
        assertTrue(WebConfigServer.originAllowed("http://192.168.1.10:8787",
                "192.168.1.10:8787", "http", List.of("192.168.1.10")));
    }

    @Test
    @DisplayName("反代终止 TLS：只有可信反代给的 X-Forwarded-Proto=https 才算同源")
    void httpsBehindTrustedProxy() {
        // 反代把 https 解成 http：requestScheme 由可信代理的 X-Forwarded-Proto 决定
        assertTrue(WebConfigServer.originAllowed("https://panel.example.com:8787",
                "panel.example.com:8787", "https", NO_ALLOWED),
                "可信反代场景下 https 页面 POST 必须能过");
        // 不配 trusted-proxies 时按 http 判断：https Origin 不再算同源（需要显式写进 allowed-hosts）
        assertFalse(WebConfigServer.originAllowed("https://panel.example.com:8787",
                "panel.example.com:8787", "http", NO_ALLOWED),
                "不能无条件信任 X-Forwarded-Proto：不配可信代理就该拒绝，而不是静默放行");
        // 兜底：把实际访问用的域名（含端口）写进 allowed-hosts，同样能过 —— 这是给"忘了配代理"的出路
        assertTrue(WebConfigServer.originAllowed("https://panel.example.com:8787",
                "panel.example.com:8787", "http", List.of("panel.example.com:8787")));
    }

    @Test
    @DisplayName("allowed-hosts 只写主机名时忽略端口（反代换端口的兜底）")
    void allowedHostWithoutPortIgnoresPort() {
        assertTrue(WebConfigServer.originAllowed("https://panel.example.com:8443",
                "panel.example.com:8787", "http", List.of("panel.example.com")));
        // 写了端口就必须端口也对上
        assertFalse(WebConfigServer.originAllowed("https://panel.example.com:8443",
                "panel.example.com:8787", "http", List.of("panel.example.com:9443")));
        assertTrue(WebConfigServer.originAllowed("https://panel.example.com:8443",
                "panel.example.com:8787", "http", List.of("panel.example.com:8443")));
    }

    @Test
    @DisplayName("跨站来源一律拒绝")
    void crossSiteIsRejected() {
        assertFalse(WebConfigServer.originAllowed("https://evil.example.com",
                "panel.example.com:8787", "http", List.of("panel.example.com")));
        assertFalse(WebConfigServer.originAllowed("http://127.0.0.1:8787",
                "panel.example.com:8787", "http", NO_ALLOWED),
                "打本机但 Host 是别的域名，不是同源（DNS rebinding 的写操作形态）");
        assertFalse(WebConfigServer.originAllowed("http://panel.example.com:8787.evil.com",
                "panel.example.com:8787", "http", List.of("panel.example.com")),
                "后缀欺骗不能过");
        assertFalse(WebConfigServer.originAllowed("chrome-extension://abcdef",
                "panel.example.com:8787", "http", NO_ALLOWED));
    }

    @Test
    @DisplayName("Origin: null（沙箱 iframe / file://）拒绝；没有 Origin 头放行（非浏览器客户端）")
    void nullAndMissingOrigin() {
        assertFalse(WebConfigServer.originAllowed("null", "127.0.0.1:8787", "http", NO_ALLOWED),
                "null Origin 不是同源，也不该带着凭据来写配置");
        assertTrue(WebConfigServer.originAllowed(null, "127.0.0.1:8787", "http", NO_ALLOWED),
                "curl / 脚本不带 Origin，CSRF 场景下浏览器一定会带");
        assertTrue(WebConfigServer.originAllowed("  ", "127.0.0.1:8787", "http", NO_ALLOWED));
    }

    @Test
    @DisplayName("畸形 Origin / 带路径的 Origin 拒绝")
    void malformedOriginRejected() {
        assertFalse(WebConfigServer.originAllowed("http://127.0.0.1:8787/api/set",
                "127.0.0.1:8787", "http", NO_ALLOWED), "Origin 头不允许带路径");
        assertFalse(WebConfigServer.originAllowed("127.0.0.1:8787",
                "127.0.0.1:8787", "http", NO_ALLOWED), "没有 scheme 的不是合法 Origin");
        assertFalse(WebConfigServer.originAllowed("http:///path",
                "127.0.0.1:8787", "http", NO_ALLOWED));
        assertFalse(WebConfigServer.originAllowed("http://127.0.0.1:8787", null, "http", NO_ALLOWED),
                "没有 Host 头就无法判断同源");
    }

    @Test
    @DisplayName("默认端口省略写法与 Host 对得上")
    void defaultPortsMatch() {
        // 浏览器对 80/443 会省略端口，Host 头同样省略
        assertTrue(WebConfigServer.originAllowed("http://panel.example.com", "panel.example.com", "http", NO_ALLOWED));
        assertTrue(WebConfigServer.originAllowed("https://panel.example.com", "panel.example.com", "https", NO_ALLOWED));
    }

    @Test
    @DisplayName("host:port 严格解析：IPv6 方括号、缺端口、畸形串")
    void hostPortParsing() {
        assertEquals(new WebConfigServer.HostPort("::1", 8787), WebConfigServer.parseHostPort("[::1]:8787"));
        assertEquals(new WebConfigServer.HostPort("::1", -1), WebConfigServer.parseHostPort("[::1]"));
        assertEquals(new WebConfigServer.HostPort("panel.example.com", 8787),
                WebConfigServer.parseHostPort("PANEL.example.com:8787"));
        assertEquals(new WebConfigServer.HostPort("panel.example.com", -1),
                WebConfigServer.parseHostPort("panel.example.com"));
        assertEquals(null, WebConfigServer.parseHostPort(null));
        assertEquals(null, WebConfigServer.parseHostPort(""));
        // 这两个是让 allowed-hosts 兜底比较失效的关键：不能把畸形 authority 解析成"主机 a.com"
        assertEquals(null, WebConfigServer.parseHostPort("panel.example.com:8787.evil.com"));
        assertEquals(null, WebConfigServer.parseHostPort("::1"));
        assertEquals(null, WebConfigServer.parseHostPort("host:port"));
        assertEquals(null, WebConfigServer.parseHostPort("host:99999"));
        assertEquals(null, WebConfigServer.parseHostPort("a@b:80"));
        assertEquals(null, WebConfigServer.parseHostPort("a/b:80"));
    }
}
