package io.github.guseoh.scree.server.http;

import java.net.URI;

/**
 * Validates browser Origin and Sec-Fetch-Site headers against literal loopback hosts
 * to prevent localhost CSRF and Cross-Site WebSocket Hijacking (CSWSH).
 */
public final class LoopbackOriginValidator {
    private LoopbackOriginValidator() {}

    /**
     * Allows absent/blank Origin (non-browser clients such as CLI or Java HttpClient) and
     * http/https literal loopback origins (localhost, 127.0.0.0/8, ::1). Rejects "null" and remote origins.
     */
    public static boolean isAllowedOrigin(String origin) {
        if (origin == null || origin.isBlank()) {
            return true;
        }
        try {
            URI uri = URI.create(origin.trim());
            String scheme = uri.getScheme();
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
                return false;
            }
            if (uri.getUserInfo() != null) {
                return false;
            }
            String host = uri.getHost();
            if (host == null || host.isBlank()) {
                return false;
            }
            return isLiteralLoopbackHost(host);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    public static boolean isCrossSiteFetch(String secFetchSite) {
        return secFetchSite != null && "cross-site".equalsIgnoreCase(secFetchSite.trim());
    }

    private static boolean isLiteralLoopbackHost(String host) {
        String clean = host;
        if (clean.startsWith("[") && clean.endsWith("]")) {
            clean = clean.substring(1, clean.length() - 1);
        }
        if ("localhost".equalsIgnoreCase(clean) || "127.0.0.1".equals(clean)
                || "::1".equals(clean) || "0:0:0:0:0:0:0:1".equals(clean)) {
            return true;
        }
        if (clean.startsWith("127.")) {
            String[] parts = clean.split("\\.");
            if (parts.length == 4) {
                for (String p : parts) {
                    try {
                        int octet = Integer.parseInt(p);
                        if (octet < 0 || octet > 255) {
                            return false;
                        }
                    } catch (NumberFormatException ignored) {
                        return false;
                    }
                }
                return true;
            }
        }
        return false;
    }
}
