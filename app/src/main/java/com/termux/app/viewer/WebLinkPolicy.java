package com.termux.app.viewer;

import com.termux.app.compat.UrlPolicy;

import java.net.URI;

/** Top-level navigation for manually opened web links. */
final class WebLinkPolicy {
    private WebLinkPolicy() { }

    static URI embeddedUrl(String value) {
        if (!UrlPolicy.isWebUrl(value)) return null;
        URI uri = URI.create(value);
        // Workspace loopback HTTP is handled by ServiceViewerActivity and its endpoint contract.
        return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null &&
            !uri.getHost().contains("%") && uri.getPort() != 0 ? uri : null;
    }

    static boolean sameOrigin(URI initial, String value) {
        URI target = embeddedUrl(value);
        return target != null && initial.getHost().equalsIgnoreCase(target.getHost()) &&
            port(initial) == port(target);
    }

    private static int port(URI uri) {
        return uri.getPort() == -1 ? 443 : uri.getPort();
    }
}
