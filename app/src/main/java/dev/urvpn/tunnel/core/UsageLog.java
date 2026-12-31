package dev.urvpn.tunnel.core;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.util.SortedMap;
import java.util.TreeMap;

/**
 * The persistent usage log: one record per calendar day of the bytes the tunnel carried down and
 * up and how many sessions ran. The record functions are pure string-to-string over the stored
 * JSON blob, so the aggregation is unit-testable without a device; the object itself is a thin
 * SharedPreferences adapter the controller ticks into.
 */
public final class UsageLog {

    /** One day's counters. */
    public static final class Day {
        public final long rx;
        public final long tx;
        public final int sessions;

        Day(long rx, long tx, int sessions) {
            this.rx = rx;
            this.tx = tx;
            this.sessions = sessions;
        }
    }

    private static final String PREFS = "urvpn_usage";
    private static final String BLOB = "days";

    private final SharedPreferences prefs;

    private UsageLog(Context context) {
        prefs = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static UsageLog get(Context context) {
        return new UsageLog(context);
    }

    /** Adds a transfer delta to today's record. */
    public void addDelta(long dRx, long dTx) {
        if (dRx <= 0 && dTx <= 0) return;
        save(addToBlob(prefs.getString(BLOB, ""), todayKey(), dRx, dTx, 0));
    }

    /** Counts a session on today's record. */
    public void addSession() {
        save(addToBlob(prefs.getString(BLOB, ""), todayKey(), 0, 0, 1));
    }

    /** Every recorded day, oldest first: "2026-12-31" -> {rx, tx, sessions}. */
    public SortedMap<String, Day> days() {
        return readBlob(prefs.getString(BLOB, ""));
    }

    /** Wipes the log. */
    public void clear() {
        prefs.edit().remove(BLOB).apply();
    }

    private void save(String blob) {
        prefs.edit().putString(BLOB, blob).apply();
    }

    // ------------------------------------------------------------------ pure helpers

    /** "2026-12-31" for the local time now. */
    public static String todayKey() {
        return dayKey(System.currentTimeMillis());
    }

    /** "2026-12-31" for the given time, in the default time zone. */
    public static String dayKey(long timeMillis) {
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US);
        return f.format(new java.util.Date(timeMillis));
    }

    /**
     * Adds deltas and a session count to one day of the blob, keeping at most the newest
     * {@link #KEEP_DAYS} days. Malformed records are dropped rather than trusted.
     */
    static String addToBlob(String blob, String dayKey, long dRx, long dTx, int sessions) {
        SortedMap<String, Day> days = readBlob(blob);
        Day old = days.get(dayKey);
        if (old == null) old = new Day(0, 0, 0);
        days.put(dayKey, new Day(old.rx + Math.max(0, dRx), old.tx + Math.max(0, dTx),
                old.sessions + Math.max(0, sessions)));
        while (days.size() > KEEP_DAYS) {
            days.remove(days.firstKey());
        }
        return writeBlob(days);
    }

    /** Parses the blob; an unreadable blob reads as no days. */
    static SortedMap<String, Day> readBlob(String blob) {
        SortedMap<String, Day> out = new TreeMap<>();
        if (blob == null || blob.isEmpty()) return out;
        try {
            JSONObject o = new JSONObject(blob);
            java.util.Iterator<String> keys = o.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                JSONObject day = o.optJSONObject(key);
                if (day == null) continue;
                out.put(key, new Day(Math.max(0, day.optLong("rx")),
                        Math.max(0, day.optLong("tx")), Math.max(0, day.optInt("s"))));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    static String writeBlob(SortedMap<String, Day> days) {
        JSONObject o = new JSONObject();
        try {
            for (SortedMap.Entry<String, Day> e : days.entrySet()) {
                o.put(e.getKey(), new JSONObject()
                        .put("rx", e.getValue().rx)
                        .put("tx", e.getValue().tx)
                        .put("s", e.getValue().sessions));
            }
        } catch (Exception ignored) {
        }
        return o.toString();
    }

    /** How many days the log keeps (six months, well past the monthly view's window). */
    static final int KEEP_DAYS = 186;
}
