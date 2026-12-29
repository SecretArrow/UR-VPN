package dev.urvpn.tunnel.bridge;

import static org.junit.Assert.*;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

public class BridgePolicyTest {
    @Test public void bundledDemoAlwaysAllowed() {
        assertTrue(BridgePolicy.isAllowed("file:///android_asset/bridge.html", BridgePolicy.parseOrigins("")));
        assertFalse(BridgePolicy.isAllowed("file:///android_asset/../secret.html", BridgePolicy.parseOrigins("")));
        assertFalse(BridgePolicy.isAllowed("file:///sdcard/x.html", BridgePolicy.parseOrigins("")));
    }

    @Test public void onlyListedOrigins() {
        List<String> origins = BridgePolicy.parseOrigins("https://Example.com:443/\nhttp://localhost:3000, https://evil.com");
        assertEquals(Arrays.asList("https://example.com", "http://localhost:3000", "https://evil.com"), origins);
        assertTrue(BridgePolicy.isAllowed("https://example.com/app?x=1#y", origins));
        assertTrue(BridgePolicy.isAllowed("https://example.com:443/app", origins));
        assertFalse(BridgePolicy.isAllowed("https://example.com:8443/", origins));
        assertFalse(BridgePolicy.isAllowed("https://www.example.com/", origins));
        assertFalse(BridgePolicy.isAllowed("https://evil.example.com/", origins));
        assertTrue(BridgePolicy.isAllowed("http://localhost:3000/page", origins));
        assertFalse(BridgePolicy.isAllowed("http://localhost/", origins));
        assertFalse(BridgePolicy.isAllowed("javascript:alert(1)", origins));
        assertFalse(BridgePolicy.isAllowed(null, origins));
        assertFalse(BridgePolicy.isAllowed("https://example.com/", BridgePolicy.parseOrigins("garbage")));
    }
}
