package dev.urvpn.tunnel.core;

import dev.urvpn.tunnel.util.Json;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;

/**
 * Reads the claims of a URnetwork client JWT. A client JWT must carry a "client_id" claim (a
 * network JWT has none); the token is a bearer secret and is never logged.
 */
public final class Jwt {
    private Jwt() {}

    /** The payload claims, or null when the text is not a JWT. */
    public static JSONObject claims(String jwt) {
        if (jwt == null) return null;
        String t = jwt.trim();
        String[] parts = t.split("\\.");
        if (parts.length < 2) return null;
        try {
            byte[] payload = java.util.Base64.getUrlDecoder().decode(parts[1]);
            return new JSONObject(new String(payload, StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        }
    }

    /** The client_id claim, or "" when absent. */
    public static String clientId(String jwt) {
        JSONObject c = claims(jwt);
        return c == null ? "" : Json.str(c, "client_id");
    }

    /** The network this client belongs to (the "network_name" claim), or "" when absent. */
    public static String networkName(String jwt) {
        JSONObject c = claims(jwt);
        return c == null ? "" : Json.str(c, "network_name");
    }

    /** Whether the token is a well-formed client JWT that has not expired (with a 60 s margin). */
    public static boolean isUsableClientJwt(String jwt) {
        JSONObject c = claims(jwt);
        if (c == null) return false;
        String cid = Json.str(c, "client_id");
        if (cid.isEmpty()) return false;
        long exp = Json.num(c, "exp");
        if (exp > 0 && exp * 1000L <= System.currentTimeMillis() + 60_000L) return false;
        return true;
    }
}
