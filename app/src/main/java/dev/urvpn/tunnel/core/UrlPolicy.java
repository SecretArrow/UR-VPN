package dev.urvpn.tunnel.core;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;

/**
 * Which URLs the JS bridge (and the in-app fetch API) may request through the tunnel. The
 * bridge is reachable from web content, so it refuses everything that is not a public http(s)
 * URL: other schemes, embedded credentials, and literal loopback/private/link-local addresses
 * (cloud metadata services, the device's own services) unless the user explicitly allows them.
 *
 * Hostnames are not resolved here on purpose: resolution happens inside the tunnel, on the
 * exit side, so the device's own network never sees the name.
 */
public final class UrlPolicy {
    private UrlPolicy() {}

    public static final class Result {
        public final boolean ok;
        public final String error;
        public final String scheme;
        public final String host;
        public final int port;
        /** Path and query, starting with "/". */
        public final String target;

        private Result(boolean ok, String error, String scheme, String host, int port, String target) {
            this.ok = ok;
            this.error = error;
            this.scheme = scheme;
            this.host = host;
            this.port = port;
            this.target = target;
        }

        static Result bad(String error) {
            return new Result(false, error, "", "", 0, "");
        }
    }

    public static Result validate(String url, boolean allowPrivate) {
        if (url == null || url.trim().isEmpty()) return Result.bad("url_kosong");
        String u = url.trim();
        if (u.length() > 4096) return Result.bad("url_terlalu_panjang");
        if (u.matches("(?i)^\\s*(javascript|data|file|content|intent|blob|about|chrome|ws|wss):.*")) {
            return Result.bad("skema_ditolak");
        }
        URI uri;
        try {
            uri = new URI(u);
        } catch (Exception e) {
            return Result.bad("url_tidak_valid");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) return Result.bad("skema_harus_http_https");
        String host = uri.getHost();
        if (host == null || host.isEmpty()) return Result.bad("host_kosong");
        // java.net.URI keeps the brackets of an IPv6 literal: "[::1]"
        if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length() - 1);
        host = host.toLowerCase(Locale.ROOT);
        if (uri.getRawUserInfo() != null) return Result.bad("kredensial_dalam_url_ditolak");
        if (!allowPrivate && isPrivateHost(host)) return Result.bad("alamat_privat_ditolak");
        int port = uri.getPort();
        if (port == -1) port = scheme.equals("https") ? 443 : 80;
        if (port < 1 || port > 65535) return Result.bad("port_tidak_valid");
        String path = uri.getRawPath();
        String query = uri.getRawQuery();
        String target = (path == null || path.isEmpty() ? "/" : path) + (query == null ? "" : "?" + query);
        return new Result(true, "", scheme, host, port, target);
    }

    static boolean isPrivateHost(String host) {
        if (host.equals("localhost") || host.endsWith(".localhost") || host.endsWith(".localdomain")) return true;
        byte[] ip = parseIpv4(host);
        if (ip == null) ip = parseIpv6(host);
        if (ip == null) return false; // a name: resolved inside the tunnel
        if (ip.length == 4) return isPrivateIpv4(ip);
        return isPrivateIpv6(ip);
    }

    static boolean isPrivateIpv4(byte[] a) {
        int b0 = a[0] & 255, b1 = a[1] & 255;
        if (b0 == 0) return true;                       // 0.0.0.0/8 "this" network
        if (b0 == 10) return true;                      // private
        if (b0 == 127) return true;                     // loopback
        if (b0 == 169 && b1 == 254) return true;        // link-local, cloud metadata
        if (b0 == 172 && b1 >= 16 && b1 <= 31) return true; // private
        if (b0 == 192 && b1 == 168) return true;        // private
        if (b0 == 100 && b1 >= 64 && b1 <= 127) return true; // CGNAT 100.64/10
        if (b0 == 192 && b1 == 0 && (a[2] & 255) == 0) return true; // 192.0.0.0/24
        if (b0 == 198 && (b1 == 18 || b1 == 19)) return true; // benchmarking
        if (b0 >= 224) return true;                     // multicast + reserved + broadcast
        return false;
    }

    static boolean isPrivateIpv6(byte[] a) {
        if (a.length != 16) return true;
        // ::1 loopback, :: unspecified
        boolean allZeroExceptLast = true;
        for (int i = 0; i < 15; i++) if (a[i] != 0) { allZeroExceptLast = false; break; }
        if (allZeroExceptLast && (a[15] == 0 || a[15] == 1)) return true;
        // fc00::/7 unique local
        if ((a[0] & 0xFE) == 0xFC) return true;
        // fe80::/10 link-local
        if ((a[0] & 0xFF) == 0xFE && (a[1] & 0xC0) == 0x80) return true;
        // IPv4-mapped ::ffff:a.b.c.d and NAT64 64:ff9b::/96
        boolean mapped = true;
        for (int i = 0; i < 10; i++) if (a[i] != 0) { mapped = false; break; }
        if (mapped && (a[10] & 0xFF) == 0xFF && (a[11] & 0xFF) == 0xFF) {
            return isPrivateIpv4(new byte[]{a[12], a[13], a[14], a[15]});
        }
        boolean nat64 = true;
        for (int i = 0; i < 12; i++) {
            int expect = i == 0 ? 0x00 : i == 1 ? 0x64 : i == 2 ? 0xFF : i == 3 ? 0x9B : 0x00;
            if ((a[i] & 0xFF) != expect) { nat64 = false; break; }
        }
        if (nat64) return isPrivateIpv4(new byte[]{a[12], a[13], a[14], a[15]});
        // 2002::/16 6to4 embeds an IPv4 address
        if ((a[0] & 0xFF) == 0x20 && (a[1] & 0xFF) == 0x02) {
            return isPrivateIpv4(new byte[]{a[2], a[3], a[4], a[5]});
        }
        return false;
    }

    static byte[] parseIpv4(String s) {
        String[] parts = s.split("\\.", -1);
        if (parts.length != 4) return null;
        byte[] out = new byte[4];
        for (int i = 0; i < 4; i++) {
            String p = parts[i];
            if (p.isEmpty() || p.length() > 3 || !p.chars().allMatch(Character::isDigit)) return null;
            int v = Integer.parseInt(p);
            if (v > 255) return null;
            out[i] = (byte) v;
        }
        return out;
    }

    /** Parses "::", full, compressed and IPv4-mapped forms; returns null when not an address. */
    static byte[] parseIpv6(String s) {
        // Only a literal ever reaches this; the charset check keeps InetAddress from resolving a name.
        if (!s.contains(":") || !s.matches("[0-9a-fA-F:.]+")) return null;
        try {
            InetAddress a = InetAddress.getByName(s);
            byte[] b = a.getAddress();
            if (b.length == 16) return b;
            // Java folds an IPv4-mapped literal (::ffff:a.b.c.d) to 4 bytes: judge the embedded IPv4
            if (b.length == 4) {
                byte[] mapped = new byte[16];
                mapped[10] = (byte) 0xFF;
                mapped[11] = (byte) 0xFF;
                System.arraycopy(b, 0, mapped, 12, 4);
                return mapped;
            }
            return null;
        } catch (UnknownHostException e) {
            return null;
        }
    }
}
