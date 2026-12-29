package dev.urvpn.tunnel.bridge;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Which pages may use the JS bridge. The bundled demo page (file:///android_asset/...) is always
 * allowed; every other page must match an origin the user entered in Settings, exactly
 * (scheme, host and port). Everything else is refused: the bridge can send requests through the
 * tunnel, so it is never handed to a page the user did not name.
 */
public final class BridgePolicy {
    private BridgePolicy() {}

    public static final String ASSET_PREFIX = "file:///android_asset/";

    /** Parses the Settings text: one origin per line or comma; empty lines ignored. */
    public static List<String> parseOrigins(String text) {
        List<String> out = new ArrayList<>();
        if (text == null) return out;
        for (String raw : text.split("[\\n,]")) {
            String s = raw.trim();
            if (s.isEmpty()) continue;
            String origin = normalizeOrigin(s);
            if (!origin.isEmpty() && !out.contains(origin)) out.add(origin);
        }
        return out;
    }

    /** "https://Example.com:443/" -> "https://example.com"; "" when not a valid origin. */
    public static String normalizeOrigin(String s) {
        try {
            URI u = new URI(s.trim());
            String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
            if (!scheme.equals("https") && !scheme.equals("http")) return "";
            String host = u.getHost();
            if (host == null || host.isEmpty()) return "";
            int port = u.getPort();
            boolean defaultPort = (scheme.equals("https") && port == 443) || (scheme.equals("http") && port == 80) || port == -1;
            return scheme + "://" + host.toLowerCase(Locale.ROOT) + (defaultPort ? "" : ":" + port);
        } catch (Exception e) {
            return "";
        }
    }

    public static boolean isAllowed(String url, List<String> allowedOrigins) {
        if (url == null) return false;
        if (url.startsWith(ASSET_PREFIX)) return !url.contains("..");
        String origin = originOf(url);
        if (origin.isEmpty()) return false;
        for (String allowed : allowedOrigins) {
            if (allowed.equals(origin)) return true;
        }
        return false;
    }

    static String originOf(String url) {
        try {
            URI u = new URI(url);
            String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
            String host = u.getHost();
            if (scheme.isEmpty() || host == null) return "";
            int port = u.getPort();
            boolean defaultPort = (scheme.equals("https") && port == 443) || (scheme.equals("http") && port == 80) || port == -1;
            return scheme + "://" + host.toLowerCase(Locale.ROOT) + (defaultPort ? "" : ":" + port);
        } catch (Exception e) {
            return "";
        }
    }
}
