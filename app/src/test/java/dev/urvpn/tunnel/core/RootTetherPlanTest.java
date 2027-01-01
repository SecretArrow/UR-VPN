package dev.urvpn.tunnel.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import dev.urvpn.tunnel.core.RootTetherPlan.Cmd;
import dev.urvpn.tunnel.core.RootTetherPlan.Iface;

/** The root tethering plan: exact commands, the cleanup that inverts them, and shell safety. */
public class RootTetherPlanTest {

    private static final Iface USB = new Iface("rndis0", "192.168.42.129", "192.168.42.0/24");
    private static final Iface WIFI = new Iface("wlan1", "192.168.43.1", "192.168.43.0/24");

    private static List<String> commands(List<Cmd> plan, boolean criticalOnly) {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (Cmd c : plan) {
            if (!criticalOnly || c.critical) out.add(c.command);
        }
        return out;
    }

    @Test
    public void setupRoutesEverySubnetIntoTheTun() {
        List<String> out = commands(RootTetherPlan.setup(
                Arrays.asList(USB, WIFI), "tun0", "10.0.0.150", "65.49.70.65", 1280), false);
        assertEquals(Collections.singletonList("ip route replace default dev tun0 table 7572"),
                out.subList(0, 1));
        assertTrue(out.contains("ip rule add pref 5000 from 192.168.42.0/24 table 7572"));
        assertTrue(out.contains("ip rule add pref 5000 from 192.168.43.0/24 table 7572"));
        assertTrue(out.contains(
                "iptables -t nat -I POSTROUTING 1 -o tun0 -s 192.168.42.0/24 -j SNAT --to-source 10.0.0.150"));
        assertTrue(out.contains(
                "iptables -t nat -I PREROUTING 1 -i rndis0 -d 192.168.42.129 -p udp --dport 53 -j DNAT --to-destination 65.49.70.65"));
        assertTrue(out.contains(
                "iptables -t nat -I PREROUTING 1 -i rndis0 -d 192.168.42.129 -p tcp --dport 53 -j DNAT --to-destination 65.49.70.65"));
        assertTrue(out.contains(
                "iptables -t mangle -I FORWARD 1 -i rndis0 -o tun0 -p tcp --tcp-flags SYN,RST SYN -j TCPMSS --set-mss 1220"));
        assertTrue(out.contains("iptables -I FORWARD 1 -i rndis0 -o tun0 -s 192.168.42.0/24 -j ACCEPT"));
        assertTrue(out.contains("iptables -I FORWARD 1 -i tun0 -o rndis0 -d 192.168.42.0/24 -j ACCEPT"));
        assertTrue(out.contains("iptables -I FORWARD 1 -i tun0 -o wlan1 -d 192.168.43.0/24 -j ACCEPT"));
        assertTrue(out.contains("sysctl -w net.ipv4.conf.tun0.rp_filter=2"));
    }

    @Test
    public void twoInterfacesOnOneSubnetShareOneRule() {
        Iface twin = new Iface("usb0", "192.168.42.1", "192.168.42.0/24");
        List<String> out = commands(RootTetherPlan.setup(
                Arrays.asList(USB, twin), "tun0", "10.0.0.150", "65.49.70.65", 1280), false);
        assertEquals(1, Collections.frequency(out,
                "ip rule add pref 5000 from 192.168.42.0/24 table 7572"));
    }

    @Test
    public void cleanupInvertsTheSetup() {
        List<Cmd> setup = RootTetherPlan.setup(Arrays.asList(USB, WIFI),
                "tun0", "10.0.0.150", "65.49.70.65", 1280);
        List<Cmd> cleanup = RootTetherPlan.cleanup(Arrays.asList(USB, WIFI),
                "tun0", "10.0.0.150", "65.49.70.65", 1280);
        assertTrue(cleanup.size() >= setup.size() - 1); // every added rule has its delete
        assertTrue(commands(cleanup, false).contains(
                "iptables -t nat -D POSTROUTING -o tun0 -s 192.168.42.0/24 -j SNAT --to-source 10.0.0.150"));
        assertTrue(commands(cleanup, false).contains(
                "ip rule del pref 5000 from 192.168.42.0/24 table 7572"));
        assertTrue(commands(cleanup, false).contains("ip route flush table 7572"));
        // nothing in the cleanup is critical: whatever is already gone is fine to be gone
        for (Cmd c : cleanup) assertFalse(c.critical);
    }

    @Test
    public void emptyOrPartialInputYieldsNothingOrTheSafeParts() {
        assertTrue(RootTetherPlan.setup(Collections.emptyList(), "tun0", "10.0.0.150", "65.49.70.65", 1280).isEmpty());
        assertTrue(RootTetherPlan.setup(null, "tun0", "10.0.0.150", "65.49.70.65", 1280).isEmpty());
        assertTrue(RootTetherPlan.setup(Arrays.asList(USB), "", "10.0.0.150", "65.49.70.65", 1280).isEmpty());
        // an interface without its own address still gets routed, just not its DNS redirect
        List<Cmd> out = RootTetherPlan.setup(Collections.singletonList(new Iface("usb0", "", "192.168.42.0/24")),
                "tun0", "10.0.0.150", "65.49.70.65", 1280);
        assertFalse(commands(out, false).toString().contains("PREROUTING"));
        assertTrue(commands(out, false).contains("ip rule add pref 5000 from 192.168.42.0/24 table 7572"));
    }

    @Test
    public void everyCommandIsAShellSafeTokenList() {
        List<Iface> ifaces = Arrays.asList(
                USB, WIFI, new Iface("usb0", "10.55.1.1", "10.55.1.0/30"));
        for (Cmd c : RootTetherPlan.setup(ifaces, "tun0", "10.0.0.150", "65.49.70.65", 1280)) {
            assertTrue(c.command, RootTetherPlan.shellSafe(c.command));
        }
        for (Cmd c : RootTetherPlan.cleanup(ifaces, "tun0", "10.0.0.150", "65.49.70.65", 1280)) {
            assertTrue(c.command, RootTetherPlan.shellSafe(c.command));
        }
        // the shell's own syntax never passes
        assertFalse(RootTetherPlan.shellSafe("iptables -A X; rm -rf /"));
        assertFalse(RootTetherPlan.shellSafe("echo `id`"));
        assertFalse(RootTetherPlan.shellSafe("echo 'hi'"));
        assertFalse(RootTetherPlan.shellSafe("echo $HOME"));
        assertFalse(RootTetherPlan.shellSafe(""));
    }

    @Test
    public void theMssFollowsTheMtuNeverBelowTheFloor() {
        List<String> out = commands(RootTetherPlan.setup(Collections.singletonList(USB),
                "tun0", "10.0.0.150", "65.49.70.65", 1400), false);
        assertTrue(out.toString().contains("--set-mss 1340"));
        out = commands(RootTetherPlan.setup(Collections.singletonList(USB),
                "tun0", "10.0.0.150", "65.49.70.65", 500), false);
        assertTrue(out.toString().contains("--set-mss 536"));
    }
}
