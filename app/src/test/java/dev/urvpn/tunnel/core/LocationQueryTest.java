package dev.urvpn.tunnel.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/** The Locations screen's sort and filter, over real location entries. */
public class LocationQueryTest {

    private static LocationEntry entry(String type, String name, int providers) {
        JSONObject o = new JSONObject();
        try {
            o.put("location_type", type);
            o.put("location_id", type + "-" + name);
            o.put("name", name);
            o.put("country", "Testland");
            o.put("country_code", "tl");
            o.put("provider_count", providers);
        } catch (Exception ignored) {}
        return LocationEntry.from(o);
    }

    @Test public void sortsByProviderCountThenName() {
        List<LocationEntry> in = new ArrayList<>();
        in.add(entry("country", "Zeta", 3));
        in.add(entry("country", "Alpha", 3));
        in.add(entry("country", "Mid", 25));
        List<LocationEntry> out = LocationQuery.apply(in, LocationQuery.SORT_PROVIDERS, LocationQuery.FILTER_ALL);
        assertEquals("Mid", out.get(0).name);
        assertEquals("Alpha", out.get(1).name); // tie broken alphabetically
        assertEquals("Zeta", out.get(2).name);
    }

    @Test public void sortsByNameCaseInsensitively() {
        List<LocationEntry> in = new ArrayList<>();
        in.add(entry("country", "Zanzibar", 9));
        in.add(entry("country", "andorra", 1));
        in.add(entry("city", "Berlin", 99));
        List<LocationEntry> out = LocationQuery.apply(in, LocationQuery.SORT_NAME, LocationQuery.FILTER_ALL);
        assertEquals("andorra", out.get(0).name);
        assertEquals("Berlin", out.get(1).name);
        assertEquals("Zanzibar", out.get(2).name);
    }

    @Test public void defaultSortKeepsTheNetworkOrder() {
        List<LocationEntry> in = new ArrayList<>();
        in.add(entry("country", "Zeta", 3));
        in.add(entry("country", "Alpha", 30));
        List<LocationEntry> out = LocationQuery.apply(in, LocationQuery.SORT_DEFAULT, LocationQuery.FILTER_ALL);
        assertEquals("Zeta", out.get(0).name);
        assertEquals("Alpha", out.get(1).name);
    }

    @Test public void filtersByKind() {
        List<LocationEntry> in = new ArrayList<>();
        in.add(entry("country", "Zeta", 3));
        in.add(entry("region", "Regio", 5));
        in.add(entry("city", "Berlin", 9));
        assertEquals(3, LocationQuery.apply(in, LocationQuery.SORT_DEFAULT, LocationQuery.FILTER_ALL).size());
        List<LocationEntry> countries = LocationQuery.apply(in, LocationQuery.SORT_DEFAULT, LocationQuery.FILTER_COUNTRIES);
        assertEquals(1, countries.size());
        assertEquals("country", countries.get(0).type);
        List<LocationEntry> cities = LocationQuery.apply(in, LocationQuery.SORT_DEFAULT, LocationQuery.FILTER_CITIES);
        assertEquals(2, cities.size());
        for (LocationEntry e : cities) assertTrue(!"country".equals(e.type));
    }

    @Test public void skipsNullAndHandlesEmptyInput() {
        List<LocationEntry> in = new ArrayList<>();
        in.add(null);
        in.add(entry("country", "One", 1));
        assertEquals(1, LocationQuery.apply(in, LocationQuery.SORT_PROVIDERS, LocationQuery.FILTER_ALL).size());
        assertTrue(LocationQuery.apply(null, LocationQuery.SORT_PROVIDERS, LocationQuery.FILTER_ALL).isEmpty());
    }

    @Test public void sortsAndFiltersTogether() {
        List<LocationEntry> in = new ArrayList<>();
        in.add(entry("country", "A", 1));
        in.add(entry("city", "Berlin", 50));
        in.add(entry("city", "Aachen", 5));
        List<LocationEntry> out = LocationQuery.apply(in, LocationQuery.SORT_PROVIDERS, LocationQuery.FILTER_CITIES);
        assertEquals(2, out.size());
        assertEquals("Berlin", out.get(0).name);
        assertEquals("Aachen", out.get(1).name);
    }
}
