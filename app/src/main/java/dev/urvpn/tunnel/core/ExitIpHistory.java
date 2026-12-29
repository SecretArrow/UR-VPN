package dev.urvpn.tunnel.core;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONException;
import dev.urvpn.tunnel.util.Json;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;

/**
 * The exit IPs this installation has used, with when each was last seen. The "avoid used IP"
 * mode reads it: an exit whose address is in the history is skipped for a fresh one.
 *
 * URnetwork never returns an exit's address before a connection, so the only way to know an
 * exit's IP is to connect and ask an IP echo service through the tunnel; this class keeps
 * what those checks saw.
 */
public final class ExitIpHistory {
    public static final class Entry {
        public final String ip;
        public final long lastSeenMillis;

        Entry(String ip, long lastSeenMillis) {
            this.ip = ip;
            this.lastSeenMillis = lastSeenMillis;
        }
    }

    private static final String PREFS = "urvpn_history";
    private static final String KEY = "ips";
    private final SharedPreferences prefs;

    public ExitIpHistory(Context context) {
        prefs = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static ExitIpHistory get(Context c) {
        return new ExitIpHistory(c);
    }

    private JSONObject load() {
        try {
            String raw = prefs.getString(KEY, "{}");
            return new JSONObject(raw == null ? "{}" : raw);
        } catch (JSONException e) {
            return new JSONObject();
        }
    }

    private void save(JSONObject o) {
        prefs.edit().putString(KEY, o.toString()).apply();
    }

    /** Whether this address was used within the retention window. */
    public boolean isUsed(String ip, int retentionDays) {
        return isUsed(load(), ip, System.currentTimeMillis(), retentionDays);
    }

    static boolean isUsed(JSONObject o, String ip, long now, int retentionDays) {
        if (ip == null || ip.isEmpty()) return false;
        long seen = Json.num(o, ip);
        if (seen <= 0) return false;
        long window = Math.max(1, retentionDays) * 86_400_000L;
        return now - seen <= window;
    }

    public void record(String ip) {
        if (ip == null || ip.isEmpty()) return;
        try {
            JSONObject o = load();
            o.put(ip, System.currentTimeMillis());
            save(o);
        } catch (JSONException ignored) {}
    }

    /** Drops entries older than the retention window. Returns how many were dropped. */
    public int prune(int retentionDays) {
        try {
            JSONObject o = load();
            int dropped = 0;
            Iterator<String> keys = o.keys();
            List<String> gone = new ArrayList<>();
            long now = System.currentTimeMillis();
            long window = Math.max(1, retentionDays) * 86_400_000L;
            while (keys.hasNext()) {
                String k = keys.next();
                if (now - Json.num(o, k) > window) gone.add(k);
            }
            for (String k : gone) {
                o.remove(k);
                dropped++;
            }
            if (dropped > 0) save(o);
            return dropped;
        } catch (Exception e) {
            return 0;
        }
    }

    public void clear() {
        save(new JSONObject());
    }

    public int size() {
        return load().length();
    }

    /** Newest first. */
    public List<Entry> entries() {
        JSONObject o = load();
        List<Entry> out = new ArrayList<>();
        Iterator<String> keys = o.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            out.add(new Entry(k, Json.num(o, k)));
        }
        Collections.sort(out, (a, b) -> Long.compare(b.lastSeenMillis, a.lastSeenMillis));
        return out;
    }
}
