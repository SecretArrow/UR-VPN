package dev.urvpn.tunnel.core;

import com.bringyour.hotspot.HotspotInterface;
import com.bringyour.hotspot.HotspotInterfaceList;

import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The tethering interfaces the SDK's hotspot proxy listens on: the phone's wi-fi hotspot, its USB
 * tethering and its bluetooth pan. Android reports the active tether list only to system apps, so
 * this reads the interfaces the way every tethering stack names them, plus whatever the platform's
 * tether broadcast named, and hands the SDK the private IPv4 prefixes it may bind.
 *
 * Only ever a downstream: the phone's own uplink (its cellular or wi-fi), the loopback and the
 * tunnel itself are never reported, so the proxy can never bind them.
 */
final class TetherIfaces {

    private TetherIfaces() {}

    /** Whether an interface name is one of Android's tethering downstreams. */
    static boolean isTetherCandidate(String name) {
        if (name == null) return false;
        String n = name.toLowerCase(Locale.ROOT);
        // the wi-fi access point, when the radio or the vendor names it apart from the client
        if (n.equals("ap0") || n.equals("ap1") || n.equals("wlan1") || n.equals("wlan2")
                || n.equals("swlan0") || n.startsWith("ap_br")) return true;
        // usb tethering: the rndis / ncm / ecm gadgets and the plain usb ethernet
        // (android's own tetherableUsbRegexs are "usb\d" and "rndis\d": match any usb<N>)
        if (n.startsWith("rndis") || n.startsWith("ncm") || n.startsWith("ecm")
                || n.matches("usb\\d+") || n.equals("usb_rndis0")) return true;
        // the bluetooth pan
        if (n.equals("bt-pan") || n.equals("bt_pan") || n.matches("pan\\d+")) return true;
        return false;
    }

    /** The subnets to route into the TUN for the transparent tether mode: every reported
     *  tether prefix with its host bits cleared ("192.168.43.1/24" -> "192.168.43.0/24").
     *  Pure conversion; an unreadable list yields an empty result. */
    static java.util.List<String> routesFor(com.bringyour.hotspot.HotspotInterfaceList interfaces) {
        java.util.List<String> out = new java.util.ArrayList<>();
        try {
            for (int i = 0; i < interfaces.len(); i++) {
                com.bringyour.hotspot.HotspotInterface iface = interfaces.get(i);
                if (iface == null) continue;
                com.bringyour.sdk.StringList addresses = iface.getAddresses();
                if (addresses == null) continue;
                for (int a = 0; a < addresses.len(); a++) {
                    String cidr = networkCidr(addresses.get(a));
                    if (cidr != null && !out.contains(cidr)) out.add(cidr);
                }
            }
        } catch (Throwable ignored) {
            // the next report converts again
        }
        return out;
    }

    /** "192.168.43.1/24" -> "192.168.43.0/24"; null when the string is not an IPv4 prefix. */
    static String networkCidr(String addressCidr) {
        try {
            if (addressCidr == null) return null;
            String[] parts = addressCidr.split("/");
            if (parts.length != 2) return null;
            String[] octets = parts[0].split("\\.");
            if (octets.length != 4) return null;
            int prefix = Integer.parseInt(parts[1]);
            if (prefix < 8 || prefix > 30) return null;
            int mask = prefix == 0 ? 0 : (0xFFFFFFFF << (32 - prefix));
            int addr = 0;
            for (String o : octets) addr = (addr << 8) | (Integer.parseInt(o) & 0xFF);
            addr &= mask;
            return String.format(java.util.Locale.ROOT, "%d.%d.%d.%d/%d",
                    (addr >>> 24) & 0xFF, (addr >>> 16) & 0xFF, (addr >>> 8) & 0xFF, addr & 0xFF, prefix);
        } catch (Throwable t) {
            return null;
        }
    }

    /** "192.168.43.1" with prefix 24 -> "192.168.43.1/24", or null when it is not a private IPv4. */
    static String ipv4Prefix(String address, short prefixLength) {
        if (address == null || prefixLength < 8 || prefixLength > 30) return null;
        String[] parts = address.split("\\.");
        if (parts.length != 4) return null;
        int first;
        try {
            first = Integer.parseInt(parts[0]);
            int[] rest = {Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), Integer.parseInt(parts[3])};
            for (int v : rest) if (v < 0 || v > 255) return null;
        } catch (NumberFormatException e) {
            return null;
        }
        // private only: the RFC 1918 ranges tethering hands out (10/8, 172.16/12, 192.168/16)
        boolean priv = first == 10 || first == 192 || (first == 172
                && Integer.parseInt(parts[1]) >= 16 && Integer.parseInt(parts[1]) <= 31);
        if (!priv) return null;
        return address + "/" + prefixLength;
    }

    /**
     * Every tether interface that is up and carries at least one private IPv4 prefix, as the SDK's
     * interface report. The extra names are whatever a tether broadcast named; they are trusted to
     * be downstreams too.
     */
    static HotspotInterfaceList current(Set<String> extraNames) {
        HotspotInterfaceList out = new HotspotInterfaceList();
        List<HotspotInterface> found = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> all = NetworkInterface.getNetworkInterfaces();
            while (all != null && all.hasMoreElements()) {
                NetworkInterface ni = all.nextElement();
                String name = ni.getName();
                boolean candidate = isTetherCandidate(name)
                        || (extraNames != null && extraNames.contains(name));
                if (!candidate) continue;
                try {
                    if (!ni.isUp() || ni.isLoopback()) continue;
                } catch (Throwable ignored) {}
                com.bringyour.sdk.StringList addresses = new com.bringyour.sdk.StringList();
                try {
                    for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                        InetAddress a = ia.getAddress();
                        if (a == null) continue;
                        String prefix = ipv4Prefix(a.getHostAddress(), ia.getNetworkPrefixLength());
                        if (prefix != null) addresses.add(prefix);
                    }
                } catch (Throwable ignored) {}
                if (addresses.len() == 0) continue;
                HotspotInterface h = new HotspotInterface();
                h.setName(name);
                h.setTethered(true);
                h.setUpstream(false);
                h.setAddresses(addresses);
                found.add(h);
            }
        } catch (Throwable ignored) {
            // no interfaces to report: the proxy simply has nothing to listen on
        }
        for (HotspotInterface h : found) out.add(h);
        return out;
    }
}
