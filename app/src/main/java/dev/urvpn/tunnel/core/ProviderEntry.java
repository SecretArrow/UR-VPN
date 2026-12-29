package dev.urvpn.tunnel.core;

import org.json.JSONArray;
import dev.urvpn.tunnel.util.Json;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** One provider (exit node) as /network/find-providers2 returns it. */
public final class ProviderEntry {
    public final String clientId;
    public final String country;
    public final String countryCode;
    public final String region;
    public final String city;
    public final long estimatedBytesPerSecond;
    public final int tier;
    public final String ipFamily;
    public final String match; // "" or "region"/"country" when found in a parent location

    private ProviderEntry(String clientId, String country, String countryCode, String region, String city,
                          long bps, int tier, String ipFamily, String match) {
        this.clientId = clientId;
        this.country = country;
        this.countryCode = countryCode;
        this.region = region;
        this.city = city;
        this.estimatedBytesPerSecond = bps;
        this.tier = tier;
        this.ipFamily = ipFamily;
        this.match = match;
    }

    static ProviderEntry from(JSONObject o) {
        JSONObject loc = Json.obj(o, "location");
        return new ProviderEntry(
                Json.str(o, "client_id"),
                loc == null ? "" : Json.str(loc, "country"),
                loc == null ? "" : Json.str(loc, "country_code"),
                loc == null ? "" : Json.str(loc, "region"),
                loc == null ? "" : Json.str(loc, "city"),
                Json.num(o, "estimated_bytes_per_second"),
                Json.intOf(o, "tier"),
                Json.str(o, "ip_family"),
                Json.str(o, "match"));
    }

    public String label() {
        String place = city.isEmpty() ? (region.isEmpty() ? country : region) : city;
        return place + (countryCode.isEmpty() ? "" : " · " + countryCode.toUpperCase());
    }

    public String flagEmoji() {
        return Flags.emoji(countryCode);
    }

    public JSONObject toJson() {
        try {
            return new JSONObject()
                    .put("client_id", clientId)
                    .put("country", country)
                    .put("country_code", countryCode)
                    .put("region", region)
                    .put("city", city)
                    .put("estimated_bytes_per_second", estimatedBytesPerSecond)
                    .put("tier", tier)
                    .put("ip_family", ipFamily)
                    .put("match", match);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    static List<ProviderEntry> list(JSONArray a) {
        List<ProviderEntry> out = new ArrayList<>();
        for (int i = 0; i < Json.len(a); i++) {
            try {
                JSONObject o = a.getJSONObject(i);
                if (o != null) out.add(from(o));
            } catch (Exception ignored) {}
        }
        return out;
    }
}
