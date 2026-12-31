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
        if (n.startsWith("rndis") || n.startsWith("ncm") || n.startsWith("ecm")
                || n.equals("usb0") || n.equals("usb1") || n.equals("usb_rndis0")) return true;
        // the bluetooth pan
        if (n.equals("bt-pan") || n.equals("bt_pan") || n.matches("pan\\d+")) return true;
        return false;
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
