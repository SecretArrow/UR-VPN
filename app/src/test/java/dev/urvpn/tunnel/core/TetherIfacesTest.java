package dev.urvpn.tunnel.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** The tether-interface classifier: which interfaces the hotspot proxy may ever listen on. */
public class TetherIfacesTest {

    @Test public void knowsTheTetherInterfaceNames() {
        // the wi-fi hotspot
        assertTrue(TetherIfaces.isTetherCandidate("ap0"));
        assertTrue(TetherIfaces.isTetherCandidate("wlan1"));
        assertTrue(TetherIfaces.isTetherCandidate("swlan0"));
        // usb tethering
        assertTrue(TetherIfaces.isTetherCandidate("usb0"));
        assertTrue(TetherIfaces.isTetherCandidate("usb2"));
        assertTrue(TetherIfaces.isTetherCandidate("rndis0"));
        assertTrue(TetherIfaces.isTetherCandidate("ncm0"));
        // the bluetooth pan
        assertTrue(TetherIfaces.isTetherCandidate("bt-pan"));
        assertTrue(TetherIfaces.isTetherCandidate("pan1"));
    }

    @Test public void refusesEverythingElse() {
        assertFalse(TetherIfaces.isTetherCandidate(null));
        assertFalse(TetherIfaces.isTetherCandidate(""));          // empty
        assertFalse(TetherIfaces.isTetherCandidate("wlan0"));     // the phone's own wi-fi
        assertFalse(TetherIfaces.isTetherCandidate("rmnet_data0")); // cellular
        assertFalse(TetherIfaces.isTetherCandidate("tun0"));      // our own tunnel
        assertFalse(TetherIfaces.isTetherCandidate("lo"));
        assertFalse(TetherIfaces.isTetherCandidate("eth0"));       // a wired uplink
    }

    @Test public void ipv4PrefixAcceptsPrivateTetherRangesOnly() {
        assertEquals("192.168.43.1/24", TetherIfaces.ipv4Prefix("192.168.43.1", (short) 24));
        assertEquals("192.168.42.129/24", TetherIfaces.ipv4Prefix("192.168.42.129", (short) 24));
        assertEquals("10.0.0.1/24", TetherIfaces.ipv4Prefix("10.0.0.1", (short) 24));
        assertEquals("172.16.5.1/24", TetherIfaces.ipv4Prefix("172.16.5.1", (short) 24));
        assertEquals("172.31.255.1/24", TetherIfaces.ipv4Prefix("172.31.255.1", (short) 24));
        // public, malformed, out-of-family and out-of-range values are refused
        assertNull(TetherIfaces.ipv4Prefix("8.8.8.8", (short) 24));
        assertNull(TetherIfaces.ipv4Prefix("172.32.0.1", (short) 24));
        assertNull(TetherIfaces.ipv4Prefix("192.168.43.999", (short) 24));
        assertNull(TetherIfaces.ipv4Prefix("192.168.43.1", (short) 0));
        assertNull(TetherIfaces.ipv4Prefix("192.168.43.1", (short) 32));
        assertNull(TetherIfaces.ipv4Prefix(null, (short) 24));
    }

    @Test public void networkCidrClearsTheHostBits() {
        // the route the transparent tether mode carries into the TUN: the network, never the host
        assertEquals("192.168.43.0/24", TetherIfaces.networkCidr("192.168.43.1/24"));
        assertEquals("10.0.0.0/8", TetherIfaces.networkCidr("10.1.2.3/8"));
        assertEquals("172.16.0.0/12", TetherIfaces.networkCidr("172.16.5.9/12"));
    }

    @Test public void networkCidrRefusesGarbageAndTooTightPrefixes() {
        assertNull(TetherIfaces.networkCidr(null));
        assertNull(TetherIfaces.networkCidr(""));               // nothing at all
        assertNull(TetherIfaces.networkCidr("garbage"));        // not an address
        assertNull(TetherIfaces.networkCidr("192.168.43.1"));   // no prefix
        assertNull(TetherIfaces.networkCidr("192.168.43.1/24/24")); // two prefixes
        assertNull(TetherIfaces.networkCidr("192.168.43/24"));    // an octet missing
        assertNull(TetherIfaces.networkCidr("192.168.43.abc/24")); // not an octet
        assertNull(TetherIfaces.networkCidr("192.168.43.0/x"));     // not a prefix number
        // /31 and /32 leave no room for a client, and sub-8 prefixes are not tether ranges
        assertNull(TetherIfaces.networkCidr("192.168.43.0/31"));
        assertNull(TetherIfaces.networkCidr("192.168.43.0/32"));
        assertNull(TetherIfaces.networkCidr("192.168.0.0/7"));
    }
}
