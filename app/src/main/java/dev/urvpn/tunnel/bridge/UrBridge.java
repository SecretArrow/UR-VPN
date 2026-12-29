package dev.urvpn.tunnel.bridge;

import android.webkit.JavascriptInterface;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import dev.urvpn.tunnel.core.AppPrefs;
import dev.urvpn.tunnel.core.LocationEntry;
import dev.urvpn.tunnel.core.ProviderEntry;
import dev.urvpn.tunnel.core.TunnelController;
import dev.urvpn.tunnel.core.TunnelHttp;
import dev.urvpn.tunnel.core.TunnelState;
import dev.urvpn.tunnel.core.UrlPolicy;
import dev.urvpn.tunnel.util.Json;

/**
 * The JavaScript interface other JS calls to use the tunnel: connect, pick a country/region/
 * city or a provider, read the exit IP and the history, and fetch a URL through the tunnel.
 * Every method returns a JSON string: {"ok":true,...} or {"ok":false,"error":{"code","message"}}.
 * No method throws: a failure of any kind becomes an "internal" error answer.
 *
 * Calls arrive on the WebView's bridge thread (never the UI thread), so the synchronous
 * forms may wait for a connection or a request. Fetches are fail-closed: with no connected
 * tunnel they fail with "tunnel_not_connected" and never use the device's own network.
 *
 * Only pages allowed by {@link BridgePolicy} get this object; see {@link BridgeWebViewClient}.
 */
public final class UrBridge {
    public static final String NAME = "UrBridge";

    private final TunnelController controller;
    private final AppPrefs prefs;

    public UrBridge(TunnelController controller, AppPrefs prefs) {
        this.controller = controller;
        this.prefs = prefs;
    }

    private interface Body {
        String run() throws Exception;
    }

    private String guard(Body body) {
        try {
            return body.run();
        } catch (IOException e) {
            String m = e.getMessage() == null ? "fetch_gagal" : e.getMessage();
            String code;
            if (m.startsWith("url_ditolak")) code = "url_refused";
            else if (m.contains("tunnel_not_connected")) code = "tunnel_not_connected";
            else if (m.contains("timeout")) code = "timeout";
            else if (m.contains("terlalu_besar")) code = "body_too_large";
            else code = "fetch_failed";
            return fail(code, m);
        } catch (Exception e) {
            return fail("internal", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
    }

    private static JSONObject ok() {
        return new JSONObject();
    }

    private static String fail(String code, String message) {
        try {
            return new JSONObject().put("ok", false)
                    .put("error", new JSONObject().put("code", code).put("message", message == null ? code : message))
                    .toString();
        } catch (Exception e) {
            return "{\"ok\":false}";
        }
    }

    private static JSONObject parse(String s) throws Exception {
        return s == null || s.trim().isEmpty() ? new JSONObject() : new JSONObject(s);
    }

    private static String done(JSONObject o) throws Exception {
        return o.put("ok", true).toString();
    }

    // ------------------------------------------------------------------ status

    @JavascriptInterface
    public String getState() {
        return guard(() -> done(ok().put("state", controller.state().toJson())));
    }

    @JavascriptInterface
    public String getVersion() {
        return guard(() -> done(ok().put("api", 1).put("app", "UR VPN Tunnel")));
    }

    /** Waits for the tunnel to connect (or fail) and returns the state. */
    @JavascriptInterface
    public String waitForConnection(String optsJson) {
        return guard(() -> {
            JSONObject opts = parse(optsJson);
            long timeout = clamp(Json.num(opts, "timeout_ms"), 1000, 120_000, 40_000);
            long until = System.currentTimeMillis() + timeout;
            while (System.currentTimeMillis() < until) {
                TunnelState s = controller.state();
                if (s.isConnected() && s.exitIpCheckedAt > 0) return done(ok().put("state", s.toJson()));
                if (!s.isBusy() && !s.isConnected()) return done(ok().put("state", s.toJson()));
                Thread.sleep(250);
            }
            return done(ok().put("state", controller.state().toJson()).put("timeout", true));
        });
    }

    // ------------------------------------------------------------------ connection

    /**
     * Connects. opts: {"location": {"type":"best_available"} | {"type":"country","location_id":"..."} |
     * {"type":"region",…} | {"type":"city",…}, "provider_id": "optional pin", "wait": true, "timeout_ms"}.
     */
    @JavascriptInterface
    public String connect(String optsJson) {
        return guard(() -> {
            JSONObject opts = parse(optsJson);
            JSONObject location = Json.obj(opts, "location");
            String pin = Json.str(opts, "provider_id");
            if (location != null) {
                controller.setDestination(normalizeDestination(location), pin);
            } else if (!pin.isEmpty()) {
                controller.setDestination(normalizeDestination(null), pin);
            }
            controller.start();
            boolean wait = opts.isNull("wait") ? true : opts.getBoolean("wait");
            if (!wait) return done(ok().put("state", controller.state().toJson()));
            long timeout = clamp(Json.num(opts, "timeout_ms"), 1000, 120_000, 45_000);
            long until = System.currentTimeMillis() + timeout;
            while (System.currentTimeMillis() < until) {
                TunnelState s = controller.state();
                if (s.isConnected() && s.exitIpCheckedAt > 0) return done(ok().put("state", s.toJson()));
                if (!s.isBusy() && !s.isConnected()) return done(ok().put("state", s.toJson()));
                Thread.sleep(250);
            }
            return done(ok().put("state", controller.state().toJson()).put("timeout", true));
        });
    }

    @JavascriptInterface
    public String disconnect() {
        return guard(() -> {
            controller.stop();
            return done(ok().put("state", controller.state().toJson()));
        });
    }

    /** A new exit IP (see TunnelController.rotate). */
    @JavascriptInterface
    public String rotate() {
        return guard(() -> {
            TunnelState now = controller.state();
            if (!now.isConnected()) return fail("tunnel_not_connected", "Tunnel belum terhubung");
            final String before = now.exitIp;
            controller.rotate();
            long until = System.currentTimeMillis() + 45_000;
            while (System.currentTimeMillis() < until) {
                TunnelState s = controller.state();
                if (s.isConnected() && s.exitIpCheckedAt > 0 && !s.exitIp.isEmpty() && !s.exitIp.equals(before)) {
                    return done(ok().put("state", s.toJson()));
                }
                if (!s.isBusy() && !s.isConnected()) return done(ok().put("state", s.toJson()));
                Thread.sleep(300);
            }
            return done(ok().put("state", controller.state().toJson()).put("timeout", true));
        });
    }

    @JavascriptInterface
    public String getExitIp() {
        return guard(() -> {
            TunnelState s = controller.state();
            if (!s.isConnected()) return fail("tunnel_not_connected", "Tunnel belum terhubung");
            return done(ok().put("ip", s.exitIp).put("fresh", s.exitIpFresh).put("checked_at", s.exitIpCheckedAt));
        });
    }

    // ------------------------------------------------------------------ locations and providers

    @JavascriptInterface
    public String listLocations(String query) {
        return guard(() -> {
            final CountDownLatch latch = new CountDownLatch(1);
            final Object[] result = new Object[1];
            controller.locations(query == null ? "" : query, (locations, error) -> {
                try {
                    if (error != null) result[0] = fail(error, "Gagal membaca lokasi");
                    else {
                        JSONArray arr = new JSONArray();
                        for (LocationEntry l : locations) arr.put(l.toJson());
                        result[0] = done(ok().put("locations", arr));
                    }
                } catch (Exception e) {
                    result[0] = fail("internal", e.getMessage());
                }
                latch.countDown();
            });
            if (!latch.await(45, TimeUnit.SECONDS)) return fail("timeout", "Daftar lokasi tidak menjawab");
            return (String) result[0];
        });
    }

    @JavascriptInterface
    public String listProviders(String locationId) {
        return guard(() -> {
            boolean best = locationId == null || locationId.trim().isEmpty() || "best_available".equals(locationId.trim());
            final CountDownLatch latch = new CountDownLatch(1);
            final Object[] result = new Object[1];
            controller.providers(best ? "" : locationId.trim(), best, (providers, error) -> {
                try {
                    if (error != null) result[0] = fail(error, "Gagal membaca provider");
                    else {
                        JSONArray arr = new JSONArray();
                        for (ProviderEntry p : providers) arr.put(p.toJson());
                        result[0] = done(ok().put("providers", arr));
                    }
                } catch (Exception e) {
                    result[0] = fail("internal", e.getMessage());
                }
                latch.countDown();
            });
            if (!latch.await(45, TimeUnit.SECONDS)) return fail("timeout", "Daftar provider tidak menjawab");
            return (String) result[0];
        });
    }

    // ------------------------------------------------------------------ fetch

    /**
     * Fetches through the tunnel. request: {"method":"GET","url":"https://...","headers":{...},
     * "body":"text" | "body_base64":"...", "timeout_ms":30000, "max_body_bytes":2097152,
     * "follow_redirects":true}. The answer carries status, headers, and the body as text
     * ("body") and base64 ("body_base64").
     */
    @JavascriptInterface
    public String fetch(String requestJson) {
        return guard(() -> {
            JSONObject o = parse(requestJson);
            TunnelHttp.Request r = new TunnelHttp.Request();
            String method = Json.str(o, "method");
            r.method = method.isEmpty() ? "GET" : method.toUpperCase(Locale.ROOT);
            if (!r.method.matches("GET|HEAD|POST|PUT|DELETE|PATCH|OPTIONS")) {
                return fail("bad_request", "method tidak didukung: " + r.method);
            }
            r.url = Json.str(o, "url");
            if (r.url.isEmpty()) return fail("bad_request", "url kosong");
            r.allowPrivateTargets = prefs.allowPrivateTargets();
            UrlPolicy.Result u = UrlPolicy.validate(r.url, r.allowPrivateTargets);
            if (!u.ok) return fail("url_refused", u.error);
            JSONObject headers = Json.obj(o, "headers");
            if (headers != null) {
                Iterator<String> keys = headers.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    String v = Json.str(headers, k);
                    if (!k.isEmpty()) r.headers.put(k, v);
                }
            }
            String bodyB64 = Json.str(o, "body_base64");
            if (!bodyB64.isEmpty()) {
                try {
                    r.body = java.util.Base64.getDecoder().decode(bodyB64);
                } catch (IllegalArgumentException e) {
                    return fail("bad_request", "body_base64 tidak valid");
                }
            } else {
                String body = Json.str(o, "body");
                if (!body.isEmpty()) r.body = body.getBytes(StandardCharsets.UTF_8);
            }
            r.timeoutMillis = clamp(Json.num(o, "timeout_ms"), 1000, 120_000, prefs.fetchTimeoutSeconds() * 1000L);
            r.maxBodyBytes = clamp(Json.num(o, "max_body_bytes"), 1024, 8L * 1024 * 1024, prefs.maxBodyKb() * 1024L);
            r.followRedirects = o.isNull("follow_redirects") || o.optBoolean("follow_redirects", true);
            TunnelHttp.Response resp = controller.fetchSync(r);
            JSONObject hs = new JSONObject();
            for (Map.Entry<String, List<String>> e : resp.headers.entrySet()) {
                JSONArray a = new JSONArray();
                for (String v : e.getValue()) a.put(v);
                hs.put(e.getKey(), a);
            }
            JSONObject out = ok()
                    .put("status", resp.code)
                    .put("message", resp.message)
                    .put("url", resp.finalUrl)
                    .put("elapsed_ms", resp.elapsedMillis)
                    .put("truncated", resp.truncated)
                    .put("headers", hs)
                    .put("body", resp.bodyText())
                    .put("body_base64", java.util.Base64.getEncoder().encodeToString(resp.body));
            return done(out);
        });
    }

    // ------------------------------------------------------------------ history

    @JavascriptInterface
    public String getHistory() {
        return guard(() -> {
            JSONArray arr = new JSONArray();
            for (dev.urvpn.tunnel.core.ExitIpHistory.Entry e : controller.history().entries()) {
                arr.put(new JSONObject().put("ip", e.ip).put("last_seen", e.lastSeenMillis));
            }
            return done(ok().put("history", arr).put("avoid_used_ip", prefs.avoidUsedIp()));
        });
    }

    @JavascriptInterface
    public String clearHistory() {
        return guard(() -> {
            controller.clearHistory();
            return done(ok());
        });
    }

    // ------------------------------------------------------------------ helpers

    private static JSONObject normalizeDestination(JSONObject in) throws Exception {
        String type = in == null ? "" : Json.str(in, "type");
        if (type.isEmpty() || "best_available".equals(type) || "provider".equals(type)) {
            return new JSONObject().put("type", "best_available").put("name", "Best available");
        }
        return new JSONObject()
                .put("type", type)
                .put("location_id", Json.str(in, "location_id"))
                .put("name", Json.str(in, "name"))
                .put("city", Json.str(in, "city"))
                .put("region", Json.str(in, "region"))
                .put("country", Json.str(in, "country"))
                .put("country_code", Json.str(in, "country_code"));
    }

    private static long clamp(long v, long min, long max, long dflt) {
        if (v <= 0) return dflt;
        return Math.max(min, Math.min(max, v));
    }
}
