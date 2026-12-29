package dev.urvpn.tunnel.core;

import org.json.JSONArray;
import dev.urvpn.tunnel.util.Json;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** A country, region or city that has providers, as /network/find-provider-locations returns it. */
public final class LocationEntry {
    public final String type;        // country | region | city
    public final String locationId;
    public final String name;
    public final String city;
    public final String region;
    public final String country;
    public final String countryCode;
    public final int providerCount;
    public final boolean stable;
    public final boolean strongPrivacy;

    private LocationEntry(String type, String locationId, String name, String city, String region,
                          String country, String countryCode, int providerCount, boolean stable,
                          boolean strongPrivacy) {
        this.type = type;
        this.locationId = locationId;
        this.name = name;
        this.city = city;
        this.region = region;
        this.country = country;
        this.countryCode = countryCode;
        this.providerCount = providerCount;
        this.stable = stable;
        this.strongPrivacy = strongPrivacy;
    }

    static LocationEntry from(JSONObject o) {
        String type = Json.str(o, "location_type");
        String city = Json.str(o, "city");
        String region = Json.str(o, "region");
        String country = Json.str(o, "country");
        String name = Json.str(o, "name");
        if (name.isEmpty()) {
            if ("city".equals(type)) name = city;
            else if ("region".equals(type)) name = region;
            else name = country;
        }
        return new LocationEntry(type, Json.str(o, "location_id"), name, city, region, country,
                Json.str(o, "country_code"), Json.intOf(o, "provider_count"),
                Json.flag(o, "stable"), Json.flag(o, "strong_privacy"));
    }

    /** The label the lists show: "City, Region" for a city, otherwise the name. */
    public String label() {
        if ("city".equals(type) && !region.isEmpty()) return name + ", " + region;
        return name;
    }

    public String flagEmoji() {
        return Flags.emoji(countryCode);
    }

    public JSONObject toJson() {
        try {
            return new JSONObject()
                    .put("type", type)
                    .put("location_id", locationId)
                    .put("name", name)
                    .put("city", city)
                    .put("region", region)
                    .put("country", country)
                    .put("country_code", countryCode)
                    .put("provider_count", providerCount)
                    .put("stable", stable)
                    .put("strong_privacy", strongPrivacy);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    static List<LocationEntry> list(JSONArray a) {
        List<LocationEntry> out = new ArrayList<>();
        for (int i = 0; i < Json.len(a); i++) {
            try {
                JSONObject o = a.getJSONObject(i);
                if (o != null) out.add(from(o));
            } catch (Exception ignored) {}
        }
        return out;
    }
}
