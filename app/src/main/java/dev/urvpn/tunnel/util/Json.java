package dev.urvpn.tunnel.util;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Null-safe helpers around org.json: a malformed answer never throws into the caller. */
public final class Json {
    private Json() {}

    public static JSONObject parseObject(String text) throws JSONException {
        if (text == null) throw new JSONException("empty");
        return new JSONObject(text);
    }

    public static String str(JSONObject o, String key) {
        if (o == null || key == null) return "";
        try {
            return o.isNull(key) ? "" : o.optString(key, "");
        } catch (Exception e) {
            return "";
        }
    }

    public static long num(JSONObject o, String key) {
        if (o == null || key == null) return 0;
        try {
            return o.isNull(key) ? 0 : o.optLong(key, 0);
        } catch (Exception e) {
            return 0;
        }
    }

    public static int intOf(JSONObject o, String key) {
        long v = num(o, key);
        if (v > Integer.MAX_VALUE) return Integer.MAX_VALUE;
        if (v < Integer.MIN_VALUE) return Integer.MIN_VALUE;
        return (int) v;
    }

    public static boolean flag(JSONObject o, String key) {
        if (o == null || key == null) return false;
        try {
            return !o.isNull(key) && o.optBoolean(key, false);
        } catch (Exception e) {
            return false;
        }
    }

    public static JSONObject obj(JSONObject o, String key) {
        if (o == null || key == null) return null;
        try {
            if (o.isNull(key)) return null;
            JSONObject v = o.optJSONObject(key);
            return v;
        } catch (Exception e) {
            return null;
        }
    }

    public static JSONArray arr(JSONObject o, String key) {
        if (o == null || key == null) return null;
        try {
            if (o.isNull(key)) return null;
            return o.optJSONArray(key);
        } catch (Exception e) {
            return null;
        }
    }

    public static int len(JSONArray a) {
        return a == null ? 0 : a.length();
    }

    /** Escapes into a JSON string literal (without the quotes). */
    public static String quote(String s) {
        return JSONObject.quote(s == null ? "" : s);
    }
}
