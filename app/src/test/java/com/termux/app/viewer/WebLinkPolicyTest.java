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

    @Test public void rejectsAmbiguousAddressesAndOtherSchemes() {
        for (String target : new String[] {null, "/relative", "http://example.org/",
            "http://localhost.example.org/", "http://localhost./", "http://127.0.0.2/",
            "http://127.1/", "http://2130706433/", "http://[::ffff:127.0.0.1]/",
            "http://[::1%25eth0]/", "http://localhost@outside.example/", "http://outside.example@127.0.0.1/",
            "file:///private", "intent://example.org", "javascript:alert(1)", "content://test",
            "https://example.org@another.example", "https://example.org:0/", "https://example.org:65536/",
            "https://example.org\\@another.example", "https://[fe80::1%25eth0]/"}) {
            assertNull(target, WebLinkPolicy.embeddedUrl(target));
        }
    }

    @Test public void allowsOnlyExplicitLoopbackOriginsForHttp() {
        for (String host : new String[] {"localhost", "127.0.0.1", "[::1]"}) {
            URI initial = WebLinkPolicy.embeddedUrl("http://" + host + ":80/app");
            assertNotNull(initial);
            assertTrue(WebLinkPolicy.isLoopback(initial));
            assertTrue(WebLinkPolicy.sameOrigin(initial, "http://" + host + "/other"));
            assertFalse(WebLinkPolicy.sameOrigin(initial, "http://" + host + ":8080/other"));
            assertFalse(WebLinkPolicy.sameOrigin(initial, "https://" + host + ":80/other"));
        }
        assertFalse(WebLinkPolicy.sameOrigin(WebLinkPolicy.embeddedUrl("http://localhost/"), "http://127.0.0.1/"));
    }

    @Test public void rejectsCleartextOutsideThePreviewOriginAndUnsafeNavigation() {
        URI local = WebLinkPolicy.embeddedUrl("http://[::1]:8080/");
        assertTrue(WebLinkPolicy.allowRequest(local, "http://[::1]:8080/app.js", false));
        assertTrue(WebLinkPolicy.allowRequest(local, "https://example.org/app.js", false));
        assertFalse(WebLinkPolicy.allowRequest(local, "https://example.org/app.js", true));
        assertFalse(WebLinkPolicy.allowRequest(local, "http://example.org/app.js", false));
        assertFalse(WebLinkPolicy.allowRequest(local, "http://[::1]:8081/app.js", false));
        for (String url : new String[] {"file:///data/local/", "content://private", "javascript:alert(1)"}) {
            assertFalse(WebLinkPolicy.allowRequest(local, url, true));
            assertFalse(WebLinkPolicy.allowRequest(local, url, false));
        }
    }
}
