package com.termux.app.viewer;

import com.termux.app.compat.UrlPolicy;

import java.net.URI;

/** Top-level navigation for manually opened web links. */
final class WebLinkPolicy {
    private WebLinkPolicy() { }

    static URI embeddedUrl(String value) {
        if (!UrlPolicy.isWebUrl(value)) return null;
        URI uri = URI.create(value);
        if (uri.getHost() == null || uri.getHost().contains("%") || uri.getPort() == 0) return null;
        return "https".equalsIgnoreCase(uri.getScheme()) || isLoopback(uri) ? uri : null;
    }

    static boolean isLoopback(URI uri) {
        String host = uri.getHost();
        return "localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host) || "[::1]".equals(host);
    }

    static boolean sameOrigin(URI initial, String value) {
        URI target = embeddedUrl(value);
        return target != null && initial.getScheme().equalsIgnoreCase(target.getScheme()) &&
            initial.getHost().equalsIgnoreCase(target.getHost()) && port(initial) == port(target);
    }

    static boolean allowRequest(URI initial, String url, boolean mainFrame) {
        if (mainFrame || url.regionMatches(true, 0, "http:", 0, 5)) return sameOrigin(initial, url);
        URI target = embeddedUrl(url);
        return (target != null && "https".equalsIgnoreCase(target.getScheme())) ||
            url.startsWith("data:") || url.startsWith("blob:");
    }

    private static int port(URI uri) {
        if (uri.getPort() != -1) return uri.getPort();
        return "http".equalsIgnoreCase(uri.getScheme()) ? 80 : 443;
    }
}
