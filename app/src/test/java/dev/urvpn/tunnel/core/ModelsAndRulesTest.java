package dev.urvpn.tunnel.core;

import static org.junit.Assert.*;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.List;

public class ModelsAndRulesTest {
    @Test public void locationEntryFromApiShape() throws Exception {
        // the shape /network/find-provider-locations answered on 2026-12-29
        JSONObject o = new JSONObject("{\"location_id\":\"018c965a-8174-4b89-59e3-2d442c42091d\",\"location_type\":\"city\",\"name\":\"Jakarta\",\"city\":\"Jakarta\",\"region\":\"Jakarta\",\"country\":\"Indonesia\",\"country_code\":\"id\",\"city_location_id\":\"018c965a-8174-4b89-59e3-2d442c42091d\",\"provider_count\":1,\"stable\":false,\"strong_privacy\":false}");
        LocationEntry l = LocationEntry.from(o);
        assertEquals("city", l.type);
        assertEquals("Jakarta, Jakarta", l.label());
        assertEquals("🇮🇩", l.flagEmoji());
        assertEquals(1, l.providerCount);
        assertEquals("id", l.toJson().getString("country_code"));
        LocationEntry c = LocationEntry.from(new JSONObject("{\"location_type\":\"country\",\"name\":\"Indonesia\",\"country_code\":\"id\",\"provider_count\":9}"));
        assertEquals("country", c.type);
        assertEquals("", c.flagEmoji() == null ? "x" : "");
        assertEquals("🇮🇩", c.flagEmoji());
    }

    @Test public void providerEntryFromApiShape() throws Exception {
        JSONObject o = new JSONObject("{\"client_id\":\"01a177fe-555e-7bd0-a31c-f2d1f7663606\",\"estimated_bytes_per_second\":565932,\"has_estimated_bytes_per_second\":true,\"tier\":0,\"location\":{\"country\":\"Indonesia\",\"country_code\":\"id\",\"region\":\"Jakarta\",\"city\":\"Jakarta\"},\"ip_family\":\"dualstack\"}");
        ProviderEntry p = ProviderEntry.from(o);
        assertEquals("01a177fe-555e-7bd0-a31c-f2d1f7663606", p.clientId);
        assertEquals("Jakarta · ID", p.label());
        assertEquals(565932, p.estimatedBytesPerSecond);
        List<ProviderEntry> list = ProviderEntry.list(new JSONArray().put(o).put("junk"));
        assertEquals(1, list.size());
    }

    @Test public void historyWindow() throws Exception {
        JSONObject h = new JSONObject("{\"1.1.1.1\": 1000}");
        long now = 1000 + 29L * 86_400_000L;
        assertTrue(ExitIpHistory.isUsed(h, "1.1.1.1", now, 30));
        assertFalse(ExitIpHistory.isUsed(h, "1.1.1.1", 1000 + 31L * 86_400_000L, 30));
        assertFalse(ExitIpHistory.isUsed(h, "2.2.2.2", now, 30));
        assertFalse(ExitIpHistory.isUsed(h, "", now, 30));
    }

    @Test public void jwtClaims() {
        String jwt = "eyJhbGciOiJIUzI1NiJ9." + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                "{\"client_id\":\"abc\",\"exp\":4102444800}".getBytes()) + ".sig";
        assertEquals("abc", Jwt.clientId(jwt));
        assertTrue(Jwt.isUsableClientJwt(jwt));
        String expired = "eyJhbGciOiJIUzI1NiJ9." + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                "{\"client_id\":\"abc\",\"exp\":1}".getBytes()) + ".sig";
        assertFalse(Jwt.isUsableClientJwt(expired));
        String network = "eyJhbGciOiJIUzI1NiJ9." + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                "{\"user_id\":\"u\"}".getBytes()) + ".sig";
        assertFalse(Jwt.isUsableClientJwt(network));
        assertNull(Jwt.claims("not-a-jwt"));
    }

    @Test public void exitIpParsing() {
        assertEquals("203.0.113.7", TunnelController.parseIp("{\"ip\":\"203.0.113.7\"}", true));
        assertEquals("203.0.113.7", TunnelController.parseIp("203.0.113.7\n", false));
        assertEquals("2001:db8::1", TunnelController.parseIp("{\"ip\":\"2001:db8::1\"}", true));
        assertEquals("", TunnelController.parseIp("<html>blocked</html>", false));
        assertEquals("", TunnelController.parseIp("{\"ip\":\"not an ip\"}", true));
        assertEquals("", TunnelController.parseIp(null, true));
    }

    @Test public void capTexts() throws Exception {
        assertEquals("Tanpa batas", TunnelController.capText(new JSONObject("{\"client_id\":\"c\"}")));
        assertEquals("Bulanan: 1.2 GB dari 5.0 GB", TunnelController.capText(new JSONObject("{\"monthly_byte_limit\":5000000000,\"monthly_used_byte_count\":1234567890}")));
        assertEquals("Bulanan: 5.0 GB dari 5.0 GB (batas tercapai)", TunnelController.capText(new JSONObject("{\"capped\":true,\"capped_reason\":\"monthly\",\"monthly_byte_limit\":5000000000,\"monthly_used_byte_count\":5000000000}")));
        assertEquals("Total: 10.0 GB dari 10.0 GB (batas tercapai)", TunnelController.capText(new JSONObject("{\"capped\":true,\"capped_reason\":\"total\",\"total_byte_limit\":10000000000,\"total_used_byte_count\":10000000000}")));
    }

    @Test public void destinationLabels() throws Exception {
        assertEquals("Terbaik tersedia", TunnelController.destinationLabel(""));
        assertEquals("Terbaik tersedia", TunnelController.destinationLabel("{\"type\":\"best_available\"}"));
        assertEquals("Indonesia (ID)", TunnelController.destinationLabel(new JSONObject().put("type", "country").put("name", "Indonesia").put("country_code", "id").toString()));
        assertEquals("Jakarta, Indonesia (ID)", TunnelController.destinationLabel(new JSONObject().put("type", "city").put("name", "Jakarta").put("country", "Indonesia").put("country_code", "id").toString()));
        assertEquals("Terbaik tersedia", TunnelController.destinationLabel("broken"));
    }

    @Test public void tokenServerUrlRules() {
        Provisioner p = new Provisioner(true);
        try {
            assertEquals("https://tok.example.com", p.validateTokenServerUrl("https://tok.example.com/"));
            assertEquals("https://tok.example.com:8443", p.validateTokenServerUrl("https://tok.example.com:8443"));
            assertEquals("http://10.0.2.2:8790", p.validateTokenServerUrl("http://10.0.2.2:8790"));
            assertEquals("http://127.0.0.1:8790", p.validateTokenServerUrl("http://127.0.0.1:8790"));
        } catch (Exception e) {
            throw new AssertionError(e);
        }
        String[][] bad = {
                {"http://tok.example.com", "bad_url"},
                {"https://user:pw@tok.example.com", "bad_url"},
                {"https://tok.example.com/api", "bad_url"},
                {"https://tok.example.com?x=1", "bad_url"},
                {"ftp://tok.example.com", "bad_url"},
                {"", "bad_url"},
                {"https:///nohost", "bad_url"},
        };
        for (String[] c : bad) {
            try {
                p.validateTokenServerUrl(c[0]);
                fail("expected refusal: " + c[0]);
            } catch (Provisioner.ProvisionException e) {
                assertEquals(c[0], c[1], e.code);
            }
        }
        Provisioner release = new Provisioner(false);
        try {
            release.validateTokenServerUrl("http://10.0.2.2:8790");
            fail("release builds refuse plain http");
        } catch (Provisioner.ProvisionException expected) {
            assertEquals("bad_url", expected.code);
        }
    }

    @Test public void flags() {
        assertEquals("🇮🇩", Flags.emoji("id"));
        assertEquals("🇺🇸", Flags.emoji("US"));
        assertEquals("", Flags.emoji("idn"));
        assertEquals("", Flags.emoji(null));
    }
}
