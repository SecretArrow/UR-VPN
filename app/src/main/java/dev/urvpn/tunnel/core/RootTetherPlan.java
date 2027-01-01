package dev.urvpn.tunnel.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The root tethering plan as plain commands: what carries a tethered subnet's packets into the
 * TUN, so a PC on the phone's USB or hotspot connection rides the tunnel without setting a
 * proxy. Android never forwards a tethered client's traffic into an app's VpnService on its own;
 * with root the missing piece is a few kernel rules.
 *
 * What the commands do, for a tether interface {@code N} with address {@code A} on subnet
 * {@code S} and the tunnel on {@code T} with address {@code TA} and DNS {@code D}:
 *
 * <ul>
 *   <li>{@code ip rule pref 5000 from S table 7572} + {@code default dev T table 7572} — the
 *       forwarded packets from the subnet take the TUN. A source rule, not a mark: Android
 *       owns the fwmark space, and a tethered subnet belongs to no UID.</li>
 *   <li>{@code SNAT to TA on -o T -s S} — the packets then enter the TUN exactly like the
 *       phone's own apps' packets (source {@code TA}), so the SDK's packet flow carries them
 *       the same way, and the replies it writes back un-NAT to the client. Linux picks a free
 *       source port when two clients collide on one 5-tuple.</li>
 *   <li>{@code DNAT port 53 to D for -i N -d A} — a tethered client asks the phone (its DHCP
 *       DNS) to resolve; Android's tethering daemon would ask the carrier in the clear. The
 *       rule turns those queries into packets for the tunnel's DNS server, which the source
 *       rule then carries into the TUN where the SDK's resolver answers them.</li>
 *   <li>{@code FORWARD accept} both directions and {@code TCPMSS} for the TUN's MTU — the
 *       platform's tether rules accept only the real uplink, and the client negotiated its
 *       own MSS for a 1500-byte link.</li>
 *   <li>{@code rp_filter=2} on the TUN — loose, or strict filtering would drop the tunnel's
 *       replies for arriving from an address the main table routes elsewhere.</li>
 * </ul>
 *
 * Every command is a plain token list (no shell syntax beyond spaces) because it runs through
 * {@code su -c}; {@link #shellSafe(String)} checks that in the unit tests. The cleanup plan is
 * the exact inverse of the setup, so a stop never leaves a rule behind. Pure conversion: no
 * state, nothing Android.
 */
public final class RootTetherPlan {
    /** The routing-rule priority: below Android's fwmark rules, above the main table. */
    public static final int RULE_PREF = 5000;
    /** The routing table the tethered subnets are sent through. */
    public static final int TABLE = 7572;

    /** One tethered downstream: its name, its own IPv4 and its subnet ("192.168.42.0/24"). */
    public static final class Iface {
        public final String name;
        public final String address;
        public final String subnet;

        public Iface(String name, String address, String subnet) {
            this.name = name;
            this.address = address;
            this.subnet = subnet;
        }
    }

    /** One command and whether the whole plan fails when it does. */
    public static final class Cmd {
        public final String command;
        public final boolean critical;

        public Cmd(String command, boolean critical) {
            this.command = command;
            this.critical = critical;
        }
    }

    private RootTetherPlan() {}

    /**
     * The commands that carry the subnets into the TUN. One routing rule per distinct subnet,
     * one route, then the per-interface rules. An empty list yields nothing.
     */
    public static List<Cmd> setup(List<Iface> ifaces, String tun, String tunAddress, String dns, int mtu) {
        List<Cmd> out = new ArrayList<>();
        if (ifaces == null || ifaces.isEmpty() || bad(tun) || bad(tunAddress) || bad(dns)) return out;
        int mss = Math.max(536, mtu - 60); // IPv4 header options assumed: 1280 -> 1220
        // a rule per subnet (two interfaces on one subnet share it) and per interface for
        // everything that names one: the redirect, the MSS and the forward accept
        Map<String, Iface> bySubnet = new LinkedHashMap<>();
        Map<String, Iface> byName = new LinkedHashMap<>();
        for (Iface f : ifaces) {
            if (f == null || bad(f.name) || bad(f.subnet)) continue;
            bySubnet.putIfAbsent(f.subnet, f);
            byName.putIfAbsent(f.name, f);
        }
        if (bySubnet.isEmpty()) return out;
        out.add(new Cmd("ip route replace default dev " + tun + " table " + TABLE, true));
        for (Iface f : bySubnet.values()) {
            out.add(new Cmd("ip rule add pref " + RULE_PREF + " from " + f.subnet + " table " + TABLE, true));
            out.add(new Cmd("iptables -t nat -I POSTROUTING 1 -o " + tun + " -s " + f.subnet
                    + " -j SNAT --to-source " + tunAddress, true));
        }
        for (Iface f : byName.values()) {
            if (!bad(f.address)) {
                out.add(new Cmd("iptables -t nat -I PREROUTING 1 -i " + f.name + " -d " + f.address
                        + " -p udp --dport 53 -j DNAT --to-destination " + dns, true));
                out.add(new Cmd("iptables -t nat -I PREROUTING 1 -i " + f.name + " -d " + f.address
                        + " -p tcp --dport 53 -j DNAT --to-destination " + dns, true));
            }
            out.add(new Cmd("iptables -t mangle -I FORWARD 1 -i " + f.name + " -o " + tun
                    + " -p tcp --tcp-flags SYN,RST SYN -j TCPMSS --set-mss " + mss, false));
            out.add(new Cmd("iptables -I FORWARD 1 -i " + f.name + " -o " + tun + " -s " + f.subnet
                    + " -j ACCEPT", true));
            out.add(new Cmd("iptables -I FORWARD 1 -i " + tun + " -o " + f.name + " -d " + f.subnet
                    + " -j ACCEPT", true));
        }
        out.add(new Cmd("sysctl -w net.ipv4.conf." + tun + ".rp_filter=2", false));
        return out;
    }

    /** The exact inverse of {@link #setup}: what removes every rule it added. */
    public static List<Cmd> cleanup(List<Iface> ifaces, String tun, String tunAddress, String dns, int mtu) {
        List<Cmd> out = new ArrayList<>();
        if (ifaces == null || ifaces.isEmpty() || bad(tun) || bad(tunAddress) || bad(dns)) return out;
        int mss = Math.max(536, mtu - 60);
        Map<String, Iface> bySubnet = new LinkedHashMap<>();
        Map<String, Iface> byName = new LinkedHashMap<>();
        for (Iface f : ifaces) {
            if (f == null || bad(f.name) || bad(f.subnet)) continue;
            bySubnet.putIfAbsent(f.subnet, f);
            byName.putIfAbsent(f.name, f);
        }
        if (bySubnet.isEmpty()) return out;
        out.add(new Cmd("ip route flush table " + TABLE, false));
        for (Iface f : bySubnet.values()) {
            out.add(new Cmd("ip rule del pref " + RULE_PREF + " from " + f.subnet + " table " + TABLE, false));
            out.add(new Cmd("iptables -t nat -D POSTROUTING -o " + tun + " -s " + f.subnet
                    + " -j SNAT --to-source " + tunAddress, false));
        }
        for (Iface f : byName.values()) {
            if (!bad(f.address)) {
                out.add(new Cmd("iptables -t nat -D PREROUTING -i " + f.name + " -d " + f.address
                        + " -p udp --dport 53 -j DNAT --to-destination " + dns, false));
                out.add(new Cmd("iptables -t nat -D PREROUTING -i " + f.name + " -d " + f.address
                        + " -p tcp --dport 53 -j DNAT --to-destination " + dns, false));
            }
            out.add(new Cmd("iptables -t mangle -D FORWARD -i " + f.name + " -o " + tun
                    + " -p tcp --tcp-flags SYN,RST SYN -j TCPMSS --set-mss " + mss, false));
            out.add(new Cmd("iptables -D FORWARD -i " + f.name + " -o " + tun + " -s " + f.subnet
                    + " -j ACCEPT", false));
            out.add(new Cmd("iptables -D FORWARD -i " + tun + " -o " + f.name + " -d " + f.subnet
                    + " -j ACCEPT", false));
        }
        return out;
    }

    /**
     * The interface report as the plan's input: the name, the interface's own address (before
     * the slash) and the subnet it stands on ("192.168.42.1/24" -> "192.168.42.0/24").
     */
    public static List<Iface> ifaces(com.bringyour.hotspot.HotspotInterfaceList report) {
        List<Iface> out = new ArrayList<>();
        try {
            int n = report == null ? 0 : (int) report.len();
            for (int i = 0; i < n; i++) {
                com.bringyour.hotspot.HotspotInterface iface = report.get(i);
                if (iface == null) continue;
                com.bringyour.sdk.StringList addresses = iface.getAddresses();
                String first = null;
                int a = addresses == null ? 0 : (int) addresses.len();
                for (int j = 0; j < a; j++) {
                    String cidr = addresses.get(j);
                    if (cidr == null) continue;
                    if (first == null) {
                        int slash = cidr.indexOf('/');
                        first = slash < 0 ? cidr : cidr.substring(0, slash);
                    }
                    String subnet = TetherIfaces.networkCidr(cidr);
                    if (subnet != null) out.add(new Iface(iface.getName(), first, subnet));
                }
            }
        } catch (Throwable ignored) {
            // no interfaces to carry; the next report converts again
        }
        return out;
    }

    /** A token that is empty or blank. */
    private static boolean bad(String s) {
        return s == null || s.trim().isEmpty();
    }

    /** Whether a command is a plain token list: no shell syntax can hide in it. */
    public static boolean shellSafe(String command) {
        if (command == null) return false;
        for (int i = 0; i < command.length(); i++) {
            char c = command.charAt(i);
            // a comma is no shell syntax — iptables spells its flag lists with them
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == ' ' || c == '.' || c == '/' || c == ':' || c == '_' || c == '-' || c == '='
                    || c == ',';
            if (!ok) return false;
        }
        return !command.trim().isEmpty();
    }
}
