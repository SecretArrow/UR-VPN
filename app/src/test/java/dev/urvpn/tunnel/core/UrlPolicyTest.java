package dev.urvpn.tunnel.core;

import static org.junit.Assert.*;

import org.junit.Test;

public class UrlPolicyTest {
    private UrlPolicy.Result ok(String url) {
        UrlPolicy.Result r = UrlPolicy.validate(url, false);
        assertTrue(url + " -> " + r.error, r.ok);
        return r;
    }

    private void bad(String url, String error) {
        UrlPolicy.Result r = UrlPolicy.validate(url, false);
        assertFalse(url, r.ok);
        assertEquals(url, error, r.error);
    }

    @Test public void publicUrls() {
        UrlPolicy.Result r = ok("https://api.ipify.org?format=json");
        assertEquals("api.ipify.org", r.host);
        assertEquals(443, r.port);
        assertEquals("/?format=json", r.target);
        r = ok("http://example.com/a/b?c=d#frag");
        assertEquals(80, r.port);
        assertEquals("/a/b?c=d", r.target);
        ok("https://EXAMPLE.com:8443/x");
    }

    @Test public void refusedSchemes() {
        bad("file:///etc/passwd", "skema_ditolak");
        bad("javascript:alert(1)", "skema_ditolak");
        bad("data:text/html,x", "skema_ditolak");
        bad("content://contacts/1", "skema_ditolak");
        bad("ftp://example.com/", "skema_harus_http_https");
        bad("ws://example.com/", "skema_ditolak");
        bad("wss://example.com/", "skema_ditolak");
    }

    @Test public void refusedShapes() {
        bad("", "url_kosong");
        bad("not a url", "url_tidak_valid");
        assertFalse(UrlPolicy.validate("https://", false).ok);
        bad("https://user:pw@example.com/", "kredensial_dalam_url_ditolak");
        bad("https://example.com:70000/", "port_tidak_valid");
    }

    @Test public void privateAddressesRefused() {
        bad("http://127.0.0.1:8080/", "alamat_privat_ditolak");
        bad("http://localhost/", "alamat_privat_ditolak");
        bad("http://10.0.0.1/", "alamat_privat_ditolak");
        bad("http://192.168.1.1/router", "alamat_privat_ditolak");
        bad("http://172.16.0.1/", "alamat_privat_ditolak");
        bad("http://169.254.169.254/latest/meta-data/", "alamat_privat_ditolak");
        bad("http://100.100.100.200/", "alamat_privat_ditolak");
        bad("http://[::1]/", "alamat_privat_ditolak");
        bad("http://[fe80::1]/", "alamat_privat_ditolak");
        bad("http://[fc00::1]/", "alamat_privat_ditolak");
        bad("http://[::ffff:127.0.0.1]/", "alamat_privat_ditolak");
        bad("http://[::ffff:169.254.169.254]/", "alamat_privat_ditolak");
        bad("http://[64:ff9b::7f00:1]/", "alamat_privat_ditolak");
    }

    @Test public void publicAddressesAllowed() {
        ok("http://1.1.1.1/");
        ok("http://8.8.8.8:53/");
        ok("https://[2606:4700:4700::1111]/");
        ok("https://[2001:db8::1]/");
    }

    @Test public void privateAllowedWhenUserOptsIn() {
        UrlPolicy.Result r = UrlPolicy.validate("http://127.0.0.1:8080/", true);
        assertTrue(r.ok);
    }

    @Test public void hostnamesAreNotResolved() {
        // a name is judged by name only: resolution happens inside the tunnel
        ok("https://ipify.org/");
        bad("http://x.localhost/", "alamat_privat_ditolak");
    }
}
