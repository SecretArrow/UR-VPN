package dev.urvpn.tunnel.core;

import dev.urvpn.tunnel.util.Json;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The stored URnetwork API keys ("profiles"). Any number of keys may be added; each entry can be
 * selected with a checkbox. One selected key is used directly; several selected keys are combined
 * by round-robin rotation: every connect (and every "New IP") moves to the next selected key, so
 * consecutive connections leave through different networks.
 *
 * The whole list lives in one SecretStore blob (Android Keystore AES-GCM), so the keys are never
 * on disk in plain text, never logged and never backed up.
 */
public final class ApiKeyManager {
    public static final class Entry {
        public final String id;
        public final String label;
        public final String key;
        public boolean enabled;

        Entry(String id, String label, String key, boolean enabled) {
            this.id = id;
            this.label = label;
            this.key = key;
            this.enabled = enabled;
        }

        JSONObject toJson() {
            try {
                return new JSONObject()
                        .put("id", id)
                        .put("label", label)
                        .put("key", key)
                        .put("enabled", enabled);
            } catch (Exception e) {
                return new JSONObject();
            }
        }
    }

    private static final String ROTATION = "api_key_rotation";

    private final SecretStore secrets;

    public ApiKeyManager(SecretStore secrets) {
        this.secrets = secrets;
    }

    private List<Entry> load() {
        List<Entry> out = new ArrayList<>();
        String raw = secrets.get(SecretStore.API_KEYS);
        if (raw == null || raw.isEmpty()) return out;
        JSONArray a;
        try {
            a = new JSONArray(raw);
        } catch (Exception e) {
            return out;
        }
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            String key = Json.str(o, "key");
            if (!key.startsWith("urn_")) continue;
            out.add(new Entry(Json.str(o, "id"), Json.str(o, "label"), key, o.optBoolean("enabled", true)));
        }
        return out;
    }

    private void save(List<Entry> entries) {
        JSONArray a = new JSONArray();
        for (Entry e : entries) a.put(e.toJson());
        secrets.put(SecretStore.API_KEYS, a.toString());
    }

    /** Adds a key and selects it. Returns false when the key looks malformed or is a duplicate. */
    public boolean add(String label, String key) {
        if (key == null) return false;
        String k = key.trim();
        if (!k.startsWith("urn_") || k.length() < 16) return false;
        List<Entry> entries = load();
        for (Entry e : entries) {
            if (e.key.equals(k)) return false;
        }
        String id = UUID.randomUUID().toString();
        String name = label == null || label.trim().isEmpty() ? "Key " + (entries.size() + 1) : label.trim();
        entries.add(new Entry(id, name, k, true));
        save(entries);
        return true;
    }

    public boolean remove(String id) {
        List<Entry> entries = load();
        boolean removed = false;
        for (int i = entries.size() - 1; i >= 0; i--) {
            if (entries.get(i).id.equals(id)) {
                entries.remove(i);
                removed = true;
            }
        }
        if (removed) {
            save(entries);
            // the per-key client state goes with it
            prefsFor(id).clearClientState();
        }
        return removed;
    }

    public void setEnabled(String id, boolean enabled) {
        List<Entry> entries = load();
        for (Entry e : entries) {
            if (e.id.equals(id)) e.enabled = enabled;
        }
        save(entries);
    }

    public List<Entry> list() {
        return load();
    }

    public List<Entry> enabled() {
        List<Entry> out = new ArrayList<>();
        for (Entry e : load()) {
            if (e.enabled) out.add(e);
        }
        return out;
    }

    public String labelOf(String id) {
        for (Entry e : load()) {
            if (e.id.equals(id)) return e.label;
        }
        return "";
    }

    public Entry get(String id) {
        for (Entry e : load()) {
            if (e.id.equals(id)) return e;
        }
        return null;
    }

    /** The persisted round-robin position (which key a connect starts from). */
    private int rotationIndex() {
        String raw = secrets.get(ROTATION);
        try {
            return Integer.parseInt(raw == null ? "0" : raw.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private void rotationIndex(int value) {
        secrets.put(ROTATION, String.valueOf(value));
    }

    /**
     * The next enabled key in rotation, persisted so consecutive connects walk the list. With no
     * enabled key this returns null; with one it returns that key every time.
     */
    public Entry pickNext() {
        List<Entry> enabled = enabled();
        if (enabled.isEmpty()) return null;
        int index = Math.floorMod(rotationIndex(), enabled.size());
        return enabled.get(index);
    }

    /** Records that a key was used, advancing the rotation. */
    public void advanceRotation(Entry used) {
        if (used == null) return;
        List<Entry> enabled = enabled();
        for (int i = 0; i < enabled.size(); i++) {
            if (enabled.get(i).id.equals(used.id)) {
                rotationIndex(i + 1);
                return;
            }
        }
    }

    /** Per-key state (client id / JWT) in the secret store, keyed by the entry id. */
    public PerKeyState prefsFor(String keyId) {
        return new PerKeyState(secrets, keyId);
    }

    public static final class PerKeyState {
        private final SecretStore secrets;
        private final String id;

        PerKeyState(SecretStore secrets, String id) {
            this.secrets = secrets;
            this.id = id;
        }

        public String clientId() {
            String v = secrets.get("client_id:" + id);
            return v == null ? "" : v;
        }

        public void clientId(String v) {
            secrets.put("client_id:" + id, v);
        }

        public String jwt() {
            String v = secrets.get("client_jwt:" + id);
            return v == null ? "" : v;
        }

        public boolean jwt(String v) {
            return secrets.put("client_jwt:" + id, v);
        }

        public void clearClientState() {
            secrets.remove("client_id:" + id);
            secrets.remove("client_jwt:" + id);
        }
    }
}
