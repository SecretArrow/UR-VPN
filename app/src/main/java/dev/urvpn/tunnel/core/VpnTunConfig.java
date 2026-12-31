package dev.urvpn.tunnel.core;

import com.bringyour.sdk.Sdk;
import com.bringyour.sdk.StringList;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The TUN configuration the URnetwork SDK defines for the platform VPN: one local address per
 * family (the v4 address avoids the phone's own subnets), the tunnel's plain-DNS addresses, the
 * routes that capture every public destination (the local network stays outside on purpose —
 * printers, casting and the router keep working; see Sdk.getTunnelCaptureRoutesIpv4) and the
 * inner MTU (1280) the network's packetizer expects.
 *
 * The device values come from the running {@link TunnelSession}; the static defaults match the
 * SDK constants for the moments before a session exists. Every value has a plain-constant
 * fallback, so a device without the native SDK still yields a complete, sane configuration.
 */
public final class VpnTunConfig {
    /** connect/net_http_doh.go: the resolver stand-in every URnetwork app sends DNS to. */
    static final String DEFAULT_DNS_V4 = "65.49.70.65";
    static final String DEFAULT_DNS_V6 = "2001:db8::65:49:70:65";
    /** connect/tun.go: host 150 of the first free 10.a.b.0/24; fd00:7572:6e65::/48 host 2. */
    static final String DEFAULT_ADDRESS_V4 = "10.0.0.150";
    static final String DEFAULT_ADDRESS_V6 = "fd00:7572:6e65::2";
    /** connect/tun.go: android assigns the tunnel address "alone, /32" — a /24 would claim
     *  a whole 10.a.b.0/24 on-link through the TUN and collide with the phone's LAN when
     *  the LAN is that /24. */
    static final int PREFIX_V4 = 32;
    static final int PREFIX_V6 = 64;
    static final int DEFAULT_MTU = 1280;

    /**
     * connect/tunnel_local_routes.go, spelled out: the destinations the tunnel never captures
     * (the local network, the carrier/overlay space, link-local, multicast, broadcast).
     */
    static final List<String> EXCLUDED_V4 = Arrays.asList(
            "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "100.64.0.0/10",
            "169.254.0.0/16", "224.0.0.0/4", "255.255.255.255/32");
    static final List<String> EXCLUDED_V6 = Arrays.asList(
            "fe80::/10", "fc00::/7", "ff00::/8");

    public final String addressV4;
    public final int prefixV4;
    public final String addressV6;
    public final int prefixV6;
    public final List<String> dnsV4;
    public final List<String> dnsV6;
    public final List<String> routesV4;
    public final List<String> routesV6;
    /** The tether subnets, routed into the TUN for the transparent tether mode on top of the
     *  capture routes (which deliberately exclude the private ranges). */
    public final List<String> extraRoutes;
    public final int mtu;

    private VpnTunConfig(String addressV4, String addressV6, List<String> dnsV4, List<String> dnsV6,
                         List<String> routesV4, List<String> routesV6, List<String> extraRoutes, int mtu) {
        this.addressV4 = addressV4;
        this.prefixV4 = PREFIX_V4;
        this.addressV6 = addressV6;
        this.prefixV6 = prefixLengthIpv6();
        this.dnsV4 = dnsV4;
        this.dnsV6 = dnsV6;
        this.routesV4 = routesV4;
        this.routesV6 = routesV6;
        this.extraRoutes = extraRoutes == null ? java.util.Collections.emptyList() : extraRoutes;
        this.mtu = mtu;
    }

    /** A DNS server equal to the TUN's own address is unusable: the kernel locally
     *  terminates packets to an assigned address, so those queries never appear on the
     *  descriptor (the SDK's own app filters the same collision). */
    private static List<String> dnsNotSelf(String tunnelAddress, List<String> dns, String fallback) {
        List<String> out = new ArrayList<>();
        for (String d : dns) {
            if (d != null && !d.isEmpty() && !d.equals(tunnelAddress)) out.add(d);
        }
        if (out.isEmpty()) out.add(fallback);
        return out;
    }

    /** The SDK's prefix length for the IPv6 tunnel address; constant fallback for the JVM tests. */
    private static int prefixLengthIpv6() {
        try {
            return (int) Sdk.getTunnelLocalPrefixLengthIpv6();
        } catch (Throwable t) {
            return PREFIX_V6;
        }
    }

    /** The configuration the running session's device wants; falls back per value, never throws. */
    static VpnTunConfig fromSession(TunnelSession session) {
        return fromSession(session, null);
    }

    /** The same configuration plus the tether subnets for the transparent tether mode. */
    static VpnTunConfig fromSession(TunnelSession session, List<String> extraRoutes) {
        String addr4 = session == null ? "" : session.tunnelLocalAddress();
        if (addr4 == null || addr4.isEmpty()) addr4 = DEFAULT_ADDRESS_V4;
        String addr6 = session == null ? "" : session.tunnelLocalAddressIpv6();
        if (addr6 == null || addr6.isEmpty()) addr6 = DEFAULT_ADDRESS_V6;
        List<String> dns4 = session == null ? null : session.tunnelDnsAddresses(false);
        if (dns4 == null || dns4.isEmpty()) dns4 = defaultDns(false);
        else dns4 = dnsNotSelf(addr4, dns4, DEFAULT_DNS_V4);
        List<String> dns6 = session == null ? null : session.tunnelDnsAddresses(true);
        if (dns6 == null || dns6.isEmpty()) dns6 = defaultDns(true);
        else dns6 = dnsNotSelf(addr6, dns6, DEFAULT_DNS_V6);
        return new VpnTunConfig(addr4, addr6, dns4, dns6, captureRoutes(false), captureRoutes(true),
                extraRoutes, defaultMtu());
    }

    /** The static configuration, used before the first session of a run exists. */
    static VpnTunConfig defaults() {
        return fromSession(null);
    }

    /** "1.2.3.0/24" -> {"1.2.3.0", "24"}, or null when the string is not a prefix of its family. */
    static String[] splitPrefix(String route) {
        if (route == null) return null;
        int cut = route.lastIndexOf('/');
        if (cut <= 0 || cut == route.length() - 1) return null;
        String address = route.substring(0, cut);
        try {
            int prefix = Integer.parseInt(route.substring(cut + 1));
            if (prefix < 0 || prefix > maxPrefix(address)) return null;
            return new String[]{address, String.valueOf(prefix)};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static int maxPrefix(String address) {
        return address.contains(":") ? 128 : 32;
    }

    /** The routes the TUN captures: the SDK's list, or the exact complement of the exclusions. */
    static List<String> captureRoutes(boolean ipv6) {
        List<String> out = new ArrayList<>();
        try {
            StringList l = ipv6 ? Sdk.getTunnelCaptureRoutesIpv6() : Sdk.getTunnelCaptureRoutesIpv4();
            if (l != null) {
                long n = l.len();
                for (long i = 0; i < n; i++) {
                    String r = l.get(i);
                    if (r != null && !r.isEmpty() && splitPrefix(r) != null) out.add(r);
                }
            }
        } catch (Throwable ignored) {
            // a device without the native SDK: the complement below is the same list
        }
        if (out.isEmpty()) {
            out = complementOf(ipv6 ? EXCLUDED_V6 : EXCLUDED_V4, ipv6 ? "::" : "0.0.0.0");
        }
        return out;
    }

    /**
     * Everything in all/0 except the excluded prefixes, as the fewest aligned prefixes — the
     * same algorithm the SDK runs (tunnelCaptureRoutes), kept for the no-SDK fallback.
     */
    static List<String> complementOf(List<String> excluded, String allAddress) {
        List<String> out = new ArrayList<>();
        splitComplement(allAddress, 0, excluded, out);
        return out;
    }

    private static void splitComplement(String address, int bits, List<String> excluded, List<String> out) {
        for (String e : excluded) {
            String[] p = splitPrefix(e);
            if (p == null) continue;
            int eb = Integer.parseInt(p[1]);
            if (eb <= bits && sameNetwork(address, p[0], eb)) {
                return; // fully excluded
            }
            if (bits < eb && sameNetwork(p[0], address, bits)) {
                // this exclusion is inside: split and take both halves
                byte[] a = addressBytes(address);
                if (a == null) return;
                int byteIdx = bits / 8;
                a[byteIdx] |= (byte) (0x80 >> (bits % 8));
                String high = joinBytes(a);
                splitComplement(address, bits + 1, excluded, out);
                splitComplement(high, bits + 1, excluded, out);
                return;
            }
        }
        out.add(address + "/" + bits);
    }

    private static boolean sameNetwork(String a, String b, int bits) {
        byte[] x = addressBytes(a);
        byte[] y = addressBytes(b);
        if (x == null || y == null || x.length != y.length) return false;
        int full = bits / 8, rest = bits % 8;
        for (int i = 0; i < full; i++) if (x[i] != y[i]) return false;
        if (rest == 0) return true;
        int mask = 0xFF << (8 - rest);
        return (x[full] & mask) == (y[full] & mask);
    }

    private static byte[] addressBytes(String address) {
        if (address == null || address.isEmpty()) return null;
        try {
            if (address.contains(":")) {
                // IPv6, including the "::" zero run (expand it into all eight groups)
                String[] halves = address.split("::", -1);
                String[] left = halves[0].isEmpty() ? new String[0] : halves[0].split(":");
                String[] right = halves.length > 1 && !halves[1].isEmpty() ? halves[1].split(":") : new String[0];
                int missing;
                if (halves.length == 1) {
                    if (left.length != 8) return null;
                    missing = 0;
                } else {
                    missing = 8 - left.length - right.length;
                    if (missing < 0) return null;
                }
                int[] groups = new int[8];
                int gi = 0;
                for (String g : left) {
                    if (gi >= 8) return null;
                    groups[gi++] = Integer.parseInt(g, 16);
                }
                for (int i = 0; i < missing; i++) {
                    if (gi >= 8) return null;
                    groups[gi++] = 0;
                }
                for (String g : right) {
                    if (gi >= 8) return null;
                    groups[gi++] = Integer.parseInt(g, 16);
                }
                if (gi != 8) return null;
                byte[] out = new byte[16];
                for (int i = 0; i < 8; i++) {
                    out[i * 2] = (byte) (groups[i] >> 8);
                    out[i * 2 + 1] = (byte) groups[i];
                }
                return out;
            }
            String[] parts = address.split("\\.");
            if (parts.length == 4) { // IPv4
                byte[] out = new byte[4];
                for (int i = 0; i < 4; i++) {
                    int v = Integer.parseInt(parts[i]);
                    if (v < 0 || v > 255) return null;
                    out[i] = (byte) v;
                }
                return out;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static String joinBytes(byte[] a) {
        if (a.length == 4) {
            return (a[0] & 0xFF) + "." + (a[1] & 0xFF) + "." + (a[2] & 0xFF) + "." + (a[3] & 0xFF);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < a.length; i += 2) {
            if (sb.length() > 0) sb.append(':');
            sb.append(String.format("%x", ((a[i] & 0xFF) << 8) | (a[i + 1] & 0xFF)));
        }
        return sb.toString();
    }

    boolean isValid() {
        if (addressV4 == null || addressV4.isEmpty()) return false;
        if (addressV6 == null || addressV6.isEmpty()) return false;
        if (prefixV4 < 0 || prefixV4 > 32 || prefixV6 < 0 || prefixV6 > 128) return false;
        if (dnsV4 == null || dnsV4.isEmpty() || dnsV6 == null || dnsV6.isEmpty()) return false;
        if (routesV4 == null || routesV4.isEmpty() || routesV6 == null || routesV6.isEmpty()) return false;
        for (String r : routesV4) if (splitPrefix(r) == null) return false;
        for (String r : routesV6) if (splitPrefix(r) == null) return false;
        return mtu >= 68;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof VpnTunConfig)) return false;
        VpnTunConfig c = (VpnTunConfig) o;
        return addressV4.equals(c.addressV4) && addressV6.equals(c.addressV6)
                && mtu == c.mtu && dnsV4.equals(c.dnsV4) && dnsV6.equals(c.dnsV6)
                && routesV4.equals(c.routesV4) && routesV6.equals(c.routesV6)
                && extraRoutes.equals(c.extraRoutes);
    }

    @Override
    public int hashCode() {
        int h = addressV4.hashCode();
        h = 31 * h + addressV6.hashCode();
        h = 31 * h + mtu;
        h = 31 * h + dnsV4.hashCode();
        h = 31 * h + dnsV6.hashCode();
        h = 31 * h + routesV4.hashCode();
        h = 31 * h + routesV6.hashCode();
        h = 31 * h + extraRoutes.hashCode();
        return h;
    }

    private static int defaultMtu() {
        try {
            return (int) Sdk.getDefaultTunnelMtu();
        } catch (Throwable t) {
            return DEFAULT_MTU;
        }
    }

    /** The SDK's default tunnel DNS, with the plain-constant fallback (JVM tests have no native SDK). */
    private static List<String> defaultDns(boolean ipv6) {
        String value = null;
        try {
            value = ipv6 ? Sdk.getDefaultTunnelDnsAddressIpv6() : Sdk.getDefaultTunnelDnsAddressIpv4();
        } catch (Throwable ignored) {
        }
        return listOf(value, ipv6 ? DEFAULT_DNS_V6 : DEFAULT_DNS_V4);
    }

    private static List<String> listOf(String value, String fallback) {
        List<String> out = new ArrayList<>();
        if (value != null && !value.isEmpty()) out.add(value);
        else out.add(fallback);
        return out;
    }
}
