package com.litebrawl.web;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WebOriginTest {

    @Test
    void publicIpAndDomainOriginsMustMatchRequestHost() {
        assertTrue(WebConfigServer.sameOrigin(
                "http://114.66.25.184:8787", "114.66.25.184:8787"));
        assertTrue(WebConfigServer.sameOrigin(
                "https://mc.example.com", "mc.example.com"));
        assertTrue(WebConfigServer.sameOrigin(
                "http://localhost:8787", "LOCALHOST:8787"));
        assertTrue(WebConfigServer.sameOrigin(
                "http://[::1]:8787", "[::1]:8787"));
    }

    @Test
    void differentHostPortSchemeOrMalformedOriginIsRejected() {
        assertFalse(WebConfigServer.sameOrigin(
                "http://evil.example", "114.66.25.184:8787"));
        assertFalse(WebConfigServer.sameOrigin(
                "http://114.66.25.184:8788", "114.66.25.184:8787"));
        assertFalse(WebConfigServer.sameOrigin(
                "ftp://114.66.25.184:8787", "114.66.25.184:8787"));
        assertFalse(WebConfigServer.sameOrigin("not a uri", "114.66.25.184:8787"));
        assertFalse(WebConfigServer.sameOrigin(
                "http://114.66.25.184:8787", "114.66.25.184:bad"));
    }
}
