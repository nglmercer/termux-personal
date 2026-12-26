package com.termux.app.viewer;

import org.junit.Test;

import java.net.URI;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class WebLinkPolicyTest {
    @Test public void acceptsHttpsAndSameOriginWithDefaultPort() {
        URI initial = WebLinkPolicy.embeddedUrl("https://example.org/app");
        assertNotNull(initial);
        assertTrue(WebLinkPolicy.sameOrigin(initial, "HTTPS://EXAMPLE.org:443/other?test=1"));
        assertFalse(WebLinkPolicy.sameOrigin(initial, "https://example.org:444/app"));
        assertFalse(WebLinkPolicy.sameOrigin(initial, "https://example.org.evil.test/app"));
        assertFalse(WebLinkPolicy.sameOrigin(initial, "https://another.example/app"));
        assertFalse(WebLinkPolicy.sameOrigin(initial, "http://example.org/app"));
    }

    @Test public void onlyEmbedsUnambiguousHttpsAddresses() {
        for (String target : new String[] {null, "/relative", "http://127.0.0.1:8080",
            "file:///private", "intent://example.org", "javascript:alert(1)", "content://test",
            "https://example.org@another.example", "https://example.org:0/", "https://example.org:65536/",
            "https://example.org\\@another.example", "https://[fe80::1%25eth0]/"}) {
            assertNull(target, WebLinkPolicy.embeddedUrl(target));
        }
    }
}
