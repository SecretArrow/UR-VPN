package dev.urvpn.tunnel.core;

import org.json.JSONArray;
import org.json.JSONException;
import dev.urvpn.tunnel.util.Json;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * The control plane: the URnetwork API (https://api.bringyour.com) and, in token-server mode,
 * your own backend. Only these calls go over the device's ordinary connection; the tunnel
 * carries the app's traffic afterwards.
 *
 * Secrets are handled in memory only: this class never logs a credential and never follows
 * redirects with one (HttpURLConnection would re-send the Authorization header).
 */
public final class Provisioner {
    public static final String API_BASE = "https://api.bringyour.com";
    private static final int MAX_BODY = 2 * 1024 * 1024;
    static final String DEVICE_SPEC = "urvpn-android/tunnel";
    static final String DESCRIPTION = "UR VPN Tunnel installation";

    /** A failure with a stable code the UI can branch on. */
    public static final class ProvisionException extends Exception {
        public final String code;
        public final int httpStatus;

        ProvisionException(String code, String message) {
            this(code, message, 0);
        }

        ProvisionException(String code, String message, int httpStatus) {
            super(message == null ? code : message);
            this.code = code;
            this.httpStatus = httpStatus;
        }
    }

    /** A provisioned installation identity. */
    public static final class Credential {
        public final String clientId;
        public final String jwt;

        Credential(String clientId, String jwt) {
            this.clientId = clientId;
            this.jwt = jwt;
        }
    }

    private final boolean allowLoopbackHttp;

    public Provisioner(boolean allowLoopbackHttp) {
        this.allowLoopbackHttp = allowLoopbackHttp;
    }

    // ------------------------------------------------------------------ provisioning

    /**
     * Token-server mode: POST {server}/urnetwork/client-token with the session as bearer and the
     * installation id. The server holds the API key; the app only ever sees the client JWT.
     */
    public Credential provisionViaTokenServer(String serverUrl, String session, String installationId)
            throws ProvisionException {
        String base = validateTokenServerUrl(serverUrl);
        try {
            JSONObject body = new JSONObject().put("installation_id", installationId);
            HttpResult r = post(base + "/urnetwork/client-token", "Bearer " + session, body.toString(), 20_000);
            if (r.status != 200) {
                JSONObject err = parseQuiet(r.text);
                String code = err == null ? "" : Json.str(Json.obj(err, "error"), "code");
                String msg = err == null ? "" : Json.str(Json.obj(err, "error"), "message");
                if (r.status == 401) throw new ProvisionException("unauthorized", msg.isEmpty() ? "Session tidak valid" : msg, r.status);
                if (r.status == 409) throw new ProvisionException(code.isEmpty() ? "conflict" : code, msg, r.status);
                throw new ProvisionException("server_error", "Token server menjawab HTTP " + r.status, r.status);
            }
            JSONObject o = parseQuiet(r.text);
            if (o == null) throw new ProvisionException("bad_answer", "Jawaban token server tidak valid");
            String clientId = Json.str(o, "client_id");
            String jwt = Json.str(o, "by_client_jwt");
            return checked(clientId, jwt);
        } catch (ProvisionException e) {
            throw e;
        } catch (Exception e) {
            throw new ProvisionException("network", "Tidak dapat menjangkau token server: " + safeMessage(e));
        }
    }

    /**
     * API-key mode (personal use): provisions a new client, or reissues the stored one. The API
     * key is a root credential for the whole network; it is sent only to api.bringyour.com.
     */
    public Credential provisionViaApiKey(String apiKey, String existingClientId, String installationId)
            throws ProvisionException {
        if (apiKey == null || !apiKey.trim().startsWith("urn_")) {
            throw new ProvisionException("bad_key", "Format API key tidak dikenali (harus diawali urn_)");
        }
        String key = apiKey.trim();
        if (existingClientId != null && !existingClientId.isEmpty()) {
            try {
                JSONObject reissue = new JSONObject()
                        .put("client_id", existingClientId)
                        .put("description", DESCRIPTION)
                        .put("device_spec", DEVICE_SPEC + " " + installationId.substring(0, 8));
                return post(key, reissue);
            } catch (ProvisionException e) {
                if (!"client_gone".equals(e.code)) throw e;
                // deactivated after 30 days without a connection: provision a new one
            } catch (JSONException e) {
                throw new ProvisionException("internal", "permintaan tidak dapat dibuat");
            }
        }
        try {
            JSONObject create = new JSONObject()
                    .put("description", DESCRIPTION)
                    .put("device_spec", DEVICE_SPEC);
            return post(key, create);
        } catch (ProvisionException e) {
            throw e;
        } catch (JSONException e) {
            throw new ProvisionException("internal", "permintaan tidak dapat dibuat");
        }
    }

    private Credential post(String apiKey, JSONObject body) throws ProvisionException {
        try {
            HttpResult r = post(API_BASE + "/network/auth-client", "Bearer " + apiKey, body.toString(), 25_000);
            if (r.status != 200) {
                throw new ProvisionException("http_" + r.status, "API menjawab HTTP " + r.status, r.status);
            }
            JSONObject o = parseQuiet(r.text);
            if (o == null) throw new ProvisionException("bad_answer", "Jawaban API tidak valid");
            JSONObject err = Json.obj(o, "error");
            if (err != null) {
                String msg = Json.str(err, "message");
                if (msg.contains("Client does not exist")) throw new ProvisionException("client_gone", msg);
                if (Json.flag(err, "client_limit_exceeded")) throw new ProvisionException("client_limit", msg, 200);
                if (Json.flag(err, "upgrade_required")) throw new ProvisionException("upgrade_required", msg, 200);
                throw new ProvisionException("refused", msg);
            }
            return checked(Json.str(o, "client_id"), Json.str(o, "by_client_jwt"));
        } catch (ProvisionException e) {
            throw e;
        } catch (Exception e) {
            throw new ProvisionException("network", "Tidak dapat menjangkau api.bringyour.com: " + safeMessage(e));
        }
    }

    private static Credential checked(String clientId, String jwt) throws ProvisionException {
        if (clientId.isEmpty() || jwt.isEmpty()) throw new ProvisionException("bad_answer", "Jawaban tanpa client_id / by_client_jwt");
        String claim = Jwt.clientId(jwt);
        if (!clientId.equals(claim)) throw new ProvisionException("jwt_mismatch", "client_id JWT tidak cocok dengan jawaban");
        if (!Jwt.isUsableClientJwt(jwt)) throw new ProvisionException("jwt_expired", "JWT client sudah kedaluwarsa");
        return new Credential(clientId, jwt);
    }

    // ------------------------------------------------------------------ locations and providers

    public List<LocationEntry> findLocations(String jwt, String query) throws ProvisionException {
        try {
            JSONObject body = new JSONObject().put("query", query == null ? "" : query);
            HttpResult r = post(API_BASE + "/network/find-provider-locations", "Bearer " + jwt, body.toString(), 20_000);
            JSONObject o = parseQuiet(r.text);
            if (r.status != 200 || o == null) throw new ProvisionException("locations_failed", "Gagal membaca daftar lokasi (HTTP " + r.status + ")");
            return LocationEntry.list(Json.arr(o, "locations"));
        } catch (ProvisionException e) {
            throw e;
        } catch (Exception e) {
            throw new ProvisionException("network", "Tidak dapat menjangkau api.bringyour.com: " + safeMessage(e));
        }
    }

    /**
     * Providers for a destination: locationId of a country/region/city, or bestAvailable.
     * When excludeClientIds is given, those providers are left out (the fresh-IP walk).
     */
    public List<ProviderEntry> findProviders(String jwt, String locationId, boolean bestAvailable,
                                             int count, List<String> excludeClientIds) throws ProvisionException {
        try {
            JSONObject spec = new JSONObject();
            if (bestAvailable) spec.put("best_available", true);
            else spec.put("location_id", locationId);
            JSONArray specs = new JSONArray().put(spec);
            JSONObject body = new JSONObject()
                    .put("specs", specs)
                    .put("count", Math.max(1, Math.min(count, 100)))
                    .put("require_modern_provider", true);
            if (excludeClientIds != null && !excludeClientIds.isEmpty()) {
                body.put("exclude_client_ids", new JSONArray(excludeClientIds));
            }
            HttpResult r = post(API_BASE + "/network/find-providers2", "Bearer " + jwt, body.toString(), 20_000);
            JSONObject o = parseQuiet(r.text);
            if (r.status != 200 || o == null) throw new ProvisionException("providers_failed", "Gagal membaca daftar provider (HTTP " + r.status + ")");
            JSONObject err = Json.obj(o, "error");
            if (err != null) {
                String msg = Json.str(err, "message");
                if (Json.flag(err, "upgrade_required")) throw new ProvisionException("upgrade_required", msg);
                throw new ProvisionException("providers_refused", msg);
            }
            return ProviderEntry.list(Json.arr(o, "providers"));
        } catch (ProvisionException e) {
            throw e;
        } catch (Exception e) {
            throw new ProvisionException("network", "Tidak dapat menjangkau api.bringyour.com: " + safeMessage(e));
        }
    }

    /** The client's own data cap (Embed networks), or null when the network has no cap route. */
    public JSONObject readDataCap(String jwt) {
        try {
            HttpResult r = get(API_BASE + "/network/client-data-cap", "Bearer " + jwt);
            if (r.status != 200) return null;
            JSONObject o = parseQuiet(r.text);
            return o != null && Json.obj(o, "error") == null ? o : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** One client registered on the API key's network. */
    public static final class ClientRecord {
        public final String clientId;
        public final String description;
        public final String deviceSpec;
        /** Last authentication, unix millis; 0 when the network did not say. */
        public final long authTimeMillis;
        /** Connections the client holds right now. */
        public final int connections;

        ClientRecord(String clientId, String description, String deviceSpec, long authTimeMillis, int connections) {
            this.clientId = clientId == null ? "" : clientId;
            this.description = description == null ? "" : description;
            this.deviceSpec = deviceSpec == null ? "" : deviceSpec;
            this.authTimeMillis = authTimeMillis;
            this.connections = connections;
        }

        static List<ClientRecord> list(JSONArray a) {
            List<ClientRecord> out = new ArrayList<>();
            for (int i = 0; a != null && i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null) continue;
                long auth = 0;
                String t = Json.str(o, "auth_time");
                if (!t.isEmpty()) {
                    try {
                        auth = java.time.Instant.parse(t).toEpochMilli();
                    } catch (Exception ignored) {
                        // an unreadable time counts as unknown (0), the oldest there is
                    }
                }
                JSONArray conns = Json.arr(o, "connections");
                out.add(new ClientRecord(Json.str(o, "client_id"), Json.str(o, "description"),
                        Json.str(o, "device_spec"), auth, conns == null ? 0 : conns.length()));
            }
            return out;
        }
    }

    /** The clients registered on the key's network; the housekeeping decides what to remove. */
    public List<ClientRecord> listClients(String apiKey) throws ProvisionException {
        if (apiKey == null || apiKey.trim().isEmpty()) throw new ProvisionException("bad_key", "API key kosong");
        try {
            HttpResult r = get(API_BASE + "/network/clients", "Bearer " + apiKey.trim());
            JSONObject o = parseQuiet(r.text);
            if (r.status != 200 || o == null) {
                throw new ProvisionException("clients_failed", "Gagal membaca daftar client (HTTP " + r.status + ")");
            }
            return ClientRecord.list(Json.arr(o, "clients"));
        } catch (ProvisionException e) {
            throw e;
        } catch (Exception e) {
            throw new ProvisionException("network", "Tidak dapat menjangkau api.bringyour.com: " + safeMessage(e));
        }
    }

    /** Removes the installation's client (API key mode only). */
    public void removeClient(String apiKey, String clientId) throws ProvisionException {
        if (apiKey == null || clientId == null || clientId.isEmpty()) return;
        try {
            HttpResult r = post(API_BASE + "/network/remove-client", "Bearer " + apiKey.trim(),
                    new JSONObject().put("client_id", clientId).toString(), 20_000);
            JSONObject o = parseQuiet(r.text);
            if (r.status != 200) throw new ProvisionException("http_" + r.status, "API menjawab HTTP " + r.status, r.status);
            JSONObject err = o == null ? null : Json.obj(o, "error");
            if (err != null && !Json.str(err, "message").contains("Client does not exist")) {
                throw new ProvisionException("refused", Json.str(err, "message"));
            }
        } catch (ProvisionException e) {
            throw e;
        } catch (Exception e) {
            throw new ProvisionException("network", "Tidak dapat menjangkau api.bringyour.com: " + safeMessage(e));
        }
    }

    // ------------------------------------------------------------------ URL rules

    /**
     * A token server is an HTTPS origin, or (debug builds only) plain HTTP on the loopback
     * interface for a server on the development machine.
     */
    public String validateTokenServerUrl(String url) throws ProvisionException {
        if (url == null || url.trim().isEmpty()) throw new ProvisionException("bad_url", "URL token server kosong");
        URI uri;
        try {
            uri = new URI(url.trim());
        } catch (Exception e) {
            throw new ProvisionException("bad_url", "URL token server tidak valid");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase();
        if (host.isEmpty()) throw new ProvisionException("bad_url", "URL token server tanpa host");
        boolean loopback = host.equals("127.0.0.1") || host.equals("localhost") || host.equals("10.0.2.2") || host.equals("[::1]") || host.equals("::1");
        if ("https".equals(scheme)) {
            // ok
        } else if ("http".equals(scheme) && loopback && allowLoopbackHttp) {
            // ok: local development only
        } else {
            throw new ProvisionException("bad_url", "Token server harus HTTPS" + (allowLoopbackHttp ? " (atau HTTP loopback di build debug)" : ""));
        }
        if (uri.getRawUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) {
            throw new ProvisionException("bad_url", "URL token server hanya boleh origin (tanpa path, query, atau kredensial)");
        }
        String path = uri.getPath() == null ? "" : uri.getPath();
        if (!path.isEmpty() && !path.equals("/")) {
            throw new ProvisionException("bad_url", "URL token server hanya boleh origin (tanpa path)");
        }
        return "https".equals(scheme) || "http".equals(scheme)
                ? scheme + "://" + host + (uri.getPort() > 0 ? ":" + uri.getPort() : "")
                : url.trim();
    }

    // ------------------------------------------------------------------ HTTP

    private static final class HttpResult {
        final int status;
        final String text;

        HttpResult(int status, String text) {
            this.status = status;
            this.text = text;
        }
    }

    private HttpResult post(String url, String auth, String body, int timeoutMs) throws IOException {
        return send("POST", url, auth, body, timeoutMs);
    }

    private HttpResult get(String url, String auth) throws IOException {
        return send("GET", url, auth, null, 15_000);
    }

    private HttpResult send(String method, String url, String auth, String body, int timeoutMs) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(Math.min(timeoutMs, 15_000));
        c.setReadTimeout(timeoutMs);
        c.setRequestMethod(method);
        c.setRequestProperty("Accept", "application/json");
        if (auth != null) c.setRequestProperty("Authorization", auth);
        try {
            if (body != null) {
                c.setRequestProperty("Content-Type", "application/json");
                c.setDoOutput(true);
                c.setFixedLengthStreamingMode(body.getBytes(StandardCharsets.UTF_8).length);
                try (OutputStream out = c.getOutputStream()) {
                    out.write(body.getBytes(StandardCharsets.UTF_8));
                }
            }
            int status = c.getResponseCode();
            InputStream in = status >= 400 ? c.getErrorStream() : c.getInputStream();
            String text = readBounded(in);
            return new HttpResult(status, text);
        } finally {
            c.disconnect();
        }
    }

    private static String readBounded(InputStream in) throws IOException {
        if (in == null) return "";
        try (InputStream s = in; ByteArrayOutputStream b = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = s.read(buf)) != -1) {
                if (b.size() + n > MAX_BODY) break;
                b.write(buf, 0, n);
            }
            return new String(b.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static JSONObject parseQuiet(String text) {
        try {
            return text == null || text.isEmpty() ? null : new JSONObject(text);
        } catch (Exception e) {
            return null;
        }
    }

    private static String safeMessage(Exception e) {
        String m = e.getMessage();
        return m == null || m.isEmpty() ? e.getClass().getSimpleName() : m;
    }
}
