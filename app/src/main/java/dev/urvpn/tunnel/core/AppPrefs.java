package dev.urvpn.tunnel.core;

import android.content.Context;
import android.content.SharedPreferences;

/** Non-secret settings. Secrets never go here: see {@link SecretStore}. */
public final class AppPrefs {
    private final SharedPreferences p;

    public AppPrefs(Context context) {
        p = context.getApplicationContext().getSharedPreferences("urvpn_prefs", Context.MODE_PRIVATE);
    }

    public static AppPrefs get(Context c) {
        return new AppPrefs(c);
    }

    // ---- credential mode ----
    /** "token_server" (recommended) or "api_key". */
    public String credentialMode() { return p.getString("cred_mode", "api_key"); }
    public void credentialMode(String v) { p.edit().putString("cred_mode", v).apply(); }

    public String tokenServerUrl() { return p.getString("token_server_url", ""); }
    public void tokenServerUrl(String v) { p.edit().putString("token_server_url", v).apply(); }

    public String clientId() { return p.getString("client_id", ""); }
    public void clientId(String v) { p.edit().putString("client_id", v).apply(); }

    // ---- destination ----
    /** Selected destination as JSON: {"type":"best_available"|"country"|"region"|"city","location_id":"...","name":"...","country_code":"..."} */
    public String destinationJson() { return p.getString("destination", ""); }
    public void destinationJson(String v) { p.edit().putString("destination", v).apply(); }

    /** A pinned provider client id; "" means no pin. */
    public String pinnedProviderId() { return p.getString("pinned_provider", ""); }
    public void pinnedProviderId(String v) { p.edit().putString("pinned_provider", v).apply(); }

    // ---- options ----
    public boolean avoidUsedIp() { return p.getBoolean("avoid_used_ip", true); }
    public boolean autoSwitchDeadExit() { return p.getBoolean("auto_switch_dead_exit", true); }
    public void autoSwitchDeadExit(boolean v) { p.edit().putBoolean("auto_switch_dead_exit", v).apply(); }
    public void avoidUsedIp(boolean v) { p.edit().putBoolean("avoid_used_ip", v).apply(); }

    public int historyDays() { return p.getInt("history_days", 30); }
    public void historyDays(int v) { p.edit().putInt("history_days", v).apply(); }

    public int maxAttempts() { return p.getInt("max_attempts", 6); }
    public void maxAttempts(int v) { p.edit().putInt("max_attempts", v).apply(); }

    public boolean blockerEnabled() { return p.getBoolean("blocker", true); }
    public void blockerEnabled(boolean v) { p.edit().putBoolean("blocker", v).apply(); }

    /** One exit at a time (fixed window of 1) so the exit IP is deterministic. */
    public boolean singleExit() { return p.getBoolean("single_exit", true); }
    public void singleExit(boolean v) { p.edit().putBoolean("single_exit", v).apply(); }

    /** The device-wide Android VPN (VpnService): every app's traffic through the tunnel. */
    public boolean deviceVpn() { return p.getBoolean("device_vpn", true); }
    public void deviceVpn(boolean v) { p.edit().putBoolean("device_vpn", v).apply(); }

    /** The hotspot proxy: gadgets on the hotspot / usb tethering ride this device's tunnel. */
    public boolean hotspotProxy() { return p.getBoolean("hotspot_proxy", false); }
    public void hotspotProxy(boolean v) { p.edit().putBoolean("hotspot_proxy", v).apply(); }

    /** Root tethering: the rooted build answers true until the user says otherwise. */
    public boolean isRootTethering(boolean def) { return p.getBoolean("root_tethering", def); }
    public void rootTethering(boolean v) { p.edit().putBoolean("root_tethering", v).apply(); }

    /** What the root tethering leg last came to; RootTether's STATUS_ constants. */
    public int rootTetherStatus() { return p.getInt("root_tether_status", 0); }
    public void rootTetherStatus(int v) { p.edit().putInt("root_tether_status", v).apply(); }

    /** The Locations screen's sort and filter, as the user last chose them. */
    public int locationsSort() { return p.getInt("locations_sort", 0); }
    public void locationsSort(int v) { p.edit().putInt("locations_sort", v).apply(); }

    public int locationsFilter() { return p.getInt("locations_filter", 0); }
    public void locationsFilter(int v) { p.edit().putInt("locations_filter", v).apply(); }

    // ---- background + notifications ----

    /** The tunnel was on when the process last stopped: the boot brings it back. */
    public boolean wasRunning() { return p.getBoolean("was_running", false); }
    public void wasRunning(boolean v) { p.edit().putBoolean("was_running", v).apply(); }

    /** The forced stop's write: it must be on disk before the process goes away with it. */
    public void wasRunningNow(boolean v) {
        try {
            p.edit().putBoolean("was_running", v).commit();
        } catch (Throwable ignored) {
            // the apply variant already queued it
        }
    }

    /** The realtime event switches. */
    public boolean notifConnected() { return p.getBoolean("notif_connected", true); }
    public void notifConnected(boolean v) { p.edit().putBoolean("notif_connected", v).apply(); }

    public boolean notifDisconnected() { return p.getBoolean("notif_disconnected", true); }
    public void notifDisconnected(boolean v) { p.edit().putBoolean("notif_disconnected", v).apply(); }

    public boolean notifErrors() { return p.getBoolean("notif_errors", true); }
    public void notifErrors(boolean v) { p.edit().putBoolean("notif_errors", v).apply(); }

    public boolean notifHotspotJoin() { return p.getBoolean("notif_hotspot_join", true); }
    public void notifHotspotJoin(boolean v) { p.edit().putBoolean("notif_hotspot_join", v).apply(); }

    /** Allow fetch to reach literal private/loopback addresses (off by default). */
    public boolean allowPrivateTargets() { return p.getBoolean("allow_private", false); }
    public void allowPrivateTargets(boolean v) { p.edit().putBoolean("allow_private", v).apply(); }

    public int fetchTimeoutSeconds() { return p.getInt("fetch_timeout", 30); }
    public void fetchTimeoutSeconds(int v) { p.edit().putInt("fetch_timeout", v).apply(); }

    public int maxBodyKb() { return p.getInt("max_body_kb", 2048); }
    public void maxBodyKb(int v) { p.edit().putInt("max_body_kb", v).apply(); }

    public boolean sdkLogEnabled() { return p.getBoolean("sdk_log", false); }
    public void sdkLogEnabled(boolean v) { p.edit().putBoolean("sdk_log", v).apply(); }

    /** Set once the user has read the first-run notice. */
    public boolean noticeSeen() { return p.getBoolean("notice_seen", false); }
    public void noticeSeen(boolean v) { p.edit().putBoolean("notice_seen", v).apply(); }
}
