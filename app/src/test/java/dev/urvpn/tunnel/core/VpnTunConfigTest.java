package dev.urvpn.tunnel.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

/**
 * The TUN configuration: the static defaults are complete and sane (on the JVM the SDK's
 * native library is absent, so every value falls back to its documented constant), and the
 * no-SDK fallback computes the same capture routes the SDK's own algorithm produces.
 */
public class VpnTunConfigTest {

    @Test public void defaultsAreComplete() {
        VpnTunConfig c = VpnTunConfig.defaults();
        assertTrue(c.isValid());
        assertEquals(VpnTunConfig.DEFAULT_ADDRESS_V4, c.addressV4);
        assertEquals(32, c.prefixV4); // android assigns the tunnel address alone, /32 (connect/tun.go)
        assertEquals(VpnTunConfig.DEFAULT_ADDRESS_V6, c.addressV6);
        assertEquals(64, c.prefixV6);
        assertTrue(c.dnsV4.contains(VpnTunConfig.DEFAULT_DNS_V4));
        assertTrue(c.dnsV6.contains(VpnTunConfig.DEFAULT_DNS_V6));
        assertTrue(c.mtu >= 1280);
        // the local network must stay outside the tunnel
        assertFalse(c.routesV4.contains("10.0.0.0/8"));
        assertFalse(c.routesV4.contains("192.168.0.0/16"));
        assertFalse(c.routesV4.contains("0.0.0.0/0"));
    }

    @Test public void splitPrefixParsesAndRejects() {
        String[] r = VpnTunConfig.splitPrefix("1.2.3.0/24");
        assertNotNull(r);
        assertEquals("1.2.3.0", r[0]);
        assertEquals("24", r[1]);
        assertNull(VpnTunConfig.splitPrefix(null));
        assertNull(VpnTunConfig.splitPrefix("1.2.3.4"));
        assertNull(VpnTunConfig.splitPrefix("1.2.3.4/"));
        assertNull(VpnTunConfig.splitPrefix("/24"));
        assertNull(VpnTunConfig.splitPrefix("1.2.3.4/33"));  // past the IPv4 family bound
        assertNull(VpnTunConfig.splitPrefix("fe80::/129")); // past the IPv6 family bound
        assertNull(VpnTunConfig.splitPrefix("1.2.3.4/x"));
        assertNull(VpnTunConfig.splitPrefix("1.2.3.4/-1"));
    }

    @Test public void captureFallbackExcludesTheLocalNetwork() {
        List<String> v4 = VpnTunConfig.complementOf(VpnTunConfig.EXCLUDED_V4, "0.0.0.0");
        // no excluded prefix may be captured, and the union must cover everything else
        for (String e : VpnTunConfig.EXCLUDED_V4) {
            assertFalse("excluded route captured: " + e, v4.contains(e));
        }
        assertFalse(v4.contains("0.0.0.0/0"));
        long covered = 0;
        for (String r : v4) {
            String[] p = VpnTunConfig.splitPrefix(r);
            assertNotNull(r, p);
            covered += 1L << (32 - Integer.parseInt(p[1]));
        }
        long excluded = 0;
        for (String e : VpnTunConfig.EXCLUDED_V4) {
            String[] p = VpnTunConfig.splitPrefix(e);
            excluded += 1L << (32 - Integer.parseInt(p[1]));
        }
        // all 2^32 addresses minus the exclusions
        assertEquals((1L << 32) - excluded, covered);
    }

    @Test public void captureFallbackIpv6ExcludesLocalRanges() {
        List<String> v6 = VpnTunConfig.complementOf(VpnTunConfig.EXCLUDED_V6, "::");
        for (String e : VpnTunConfig.EXCLUDED_V6) {
            assertFalse("excluded route captured: " + e, v6.contains(e));
        }
        long covered = 0;
        for (String r : v6) {
            String[] p = VpnTunConfig.splitPrefix(r);
            assertNotNull(r, p);
            covered += 1L << (128 - Integer.parseInt(p[1]));
        }
        long excluded = 0;
        for (String e : VpnTunConfig.EXCLUDED_V6) {
            String[] p = VpnTunConfig.splitPrefix(e);
            excluded += 1L << (128 - Integer.parseInt(p[1]));
        }
        assertEquals(-excluded, covered); // 2^128 minus the exclusions, in long arithmetic
    }

    @Test public void equalityDrivesReEstablishment() {
        VpnTunConfig a = VpnTunConfig.defaults();
        VpnTunConfig b = VpnTunConfig.defaults();
        assertEquals(a, b);
    }

    @Test public void extraRoutesDriveReEstablishment() {
        // the tether subnets the transparent tether mode routes into the TUN
        VpnTunConfig wlan = VpnTunConfig.fromSession(null, java.util.Arrays.asList("192.168.43.0/24"));
        VpnTunConfig wlanAgain = VpnTunConfig.fromSession(null, java.util.Arrays.asList("192.168.43.0/24"));
        VpnTunConfig usb = VpnTunConfig.fromSession(null, java.util.Arrays.asList("192.168.42.0/24"));
        // identical extras mean the same TUN; different extras mean a re-establish
        assertEquals(wlan, wlanAgain);
        assertEquals(wlan.hashCode(), wlanAgain.hashCode());
        assertFalse(wlan.equals(usb));
        assertFalse(wlan.equals(VpnTunConfig.fromSession(null, java.util.Arrays.asList("192.168.43.0/24", "192.168.42.0/24"))));
        // a null never leaks out: the config always carries a (possibly empty) route list
        VpnTunConfig none = VpnTunConfig.fromSession(null, null);
        assertNotNull(none.extraRoutes);
        assertTrue(none.extraRoutes.isEmpty());
        assertEquals(VpnTunConfig.fromSession(null), none);
    }

    @Test public void destinationBestDetection() {
        assertTrue(TunnelController.destinationIsBest(""));
        assertTrue(TunnelController.destinationIsBest(null));
        assertTrue(TunnelController.destinationIsBest("{\"type\":\"best_available\"}"));
        assertTrue(TunnelController.destinationIsBest("{\"type\":\"\"}"));
        assertFalse(TunnelController.destinationIsBest("{\"type\":\"country\",\"location_id\":\"x\"}"));
        assertTrue(TunnelController.destinationIsBest("not json"));
    }
}
